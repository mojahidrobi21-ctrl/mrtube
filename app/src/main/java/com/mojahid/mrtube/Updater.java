package com.mojahid.mrtube;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;

/**
 * In-app auto-update via GitHub, same system as Router Control.
 * Source: raw.githubusercontent.com/mojahidrobi21-ctrl/mrtube/main/version.json
 *   {versionCode, versionName, apk_url, apk_b64_url, apk_parts, apk_sha256,
 *    apk_size, notes_bn}
 * Supports a direct .apk URL, a base64-text APK, and split base64 parts
 * (apk_parts: [urls...], each <=10MB so GitHub accepts them; downloaded in
 * order, stream-decoded into one APK, SHA-256 verified).
 */
public final class Updater {
    private Updater() {}

    public static final String VERSION_JSON_URL =
            "https://raw.githubusercontent.com/mojahidrobi21-ctrl/mrtube/main/version.json";
    private static final long CHECK_THROTTLE_MS = 30 * 60 * 1000L; // v2.7: check on open (30min throttle)

    public static class Info {
        public int versionCode;
        public String versionName = "";
        public String apkUrl = "";
        public String apkB64Url = "";
        public List<String> apkParts = new ArrayList<>();
        public String apkSha256 = "";
        public long apkSize = 0;
        public String notesBn = "";
        public boolean updateAvailable;
    }

    public interface Progress {
        void onProgress(long downloaded, long total, long speedBps);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences("mrtube", Context.MODE_PRIVATE);
    }

    public static int currentVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return (int) (Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode);
        } catch (Exception e) {
            return 1;
        }
    }

    public static String currentVersionName(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.0";
        }
    }

    /** Cached result of the last check (for the badge), or null. */
    public static Info cached(Context ctx) {
        String json = prefs(ctx).getString("update_info", null);
        if (json == null) return null;
        try {
            return parse(ctx, new JSONObject(json));
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean shouldAutoCheck(Context ctx) {
        long last = prefs(ctx).getLong("update_last_check", 0);
        return System.currentTimeMillis() - last > CHECK_THROTTLE_MS;
    }

    /** Blocking network check. Throws with a Bengali message on failure. */
    public static Info check(Context ctx) throws Exception {
        HttpURLConnection conn = open(VERSION_JSON_URL);
        int code = conn.getResponseCode();
        if (code == 404) {
            throw new Exception("Update server এখনো setup হয়নি। "
                    + "GitHub-এ \"mrtube\" repo তৈরি হলে এখান থেকে automatic update আসবে।");
        }
        if (code != 200) throw new Exception("Update check করা যায়নি (HTTP " + code + ")।");
        String body = readAll(conn.getInputStream());
        JSONObject json = new JSONObject(body);
        Info info = parse(ctx, json);
        prefs(ctx).edit()
                .putString("update_info", body)
                .putLong("update_last_check", System.currentTimeMillis())
                .apply();
        return info;
    }

    private static Info parse(Context ctx, JSONObject json) {
        Info info = new Info();
        info.versionCode = json.optInt("versionCode", 0);
        info.versionName = json.optString("versionName", "");
        info.apkUrl = json.optString("apk_url", "");
        info.apkB64Url = json.optString("apk_b64_url", "");
        JSONArray parts = json.optJSONArray("apk_parts");
        if (parts != null) {
            for (int i = 0; i < parts.length(); i++) {
                String u = parts.optString(i, "");
                if (!u.isEmpty()) info.apkParts.add(u);
            }
        }
        info.apkSha256 = json.optString("apk_sha256", "");
        info.apkSize = json.optLong("apk_size", 0);
        info.notesBn = json.optString("notes_bn", "");
        info.updateAvailable = info.versionCode > currentVersionCode(ctx)
                && (PartsUtil.isValidParts(info.apkParts)
                    || !info.apkUrl.isEmpty() || !info.apkB64Url.isEmpty());
        return info;
    }

    /**
     * Downloads the new APK (direct or base64) into external-files/updates/,
     * streaming so a large APK never sits in RAM. Verifies it is really this
     * app and really newer before returning the file.
     */
    public static File downloadApk(Context ctx, Info info, Progress progress) throws Exception {
        File dir = new File(ctx.getExternalFilesDir(null), "updates");
        if (!dir.exists()) dir.mkdirs();
        File dest = new File(dir, "MRTube-update.apk");
        File tmp = new File(dir, "update.part");

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long written;
        long startMs = System.currentTimeMillis();
        try (OutputStream fileOut = new FileOutputStream(tmp);
             DigestOutputStream out = new DigestOutputStream(fileOut, digest)) {
            if (PartsUtil.isValidParts(info.apkParts)) {
                written = downloadParts(info, out, progress, startMs);
            } else if (!info.apkUrl.isEmpty()) {
                written = downloadDirect(info.apkUrl, out, progress, startMs);
            } else if (!info.apkB64Url.isEmpty()) {
                written = downloadB64(info.apkB64Url, out, progress, startMs);
            } else {
                throw new Exception("Update file-এর link পাওয়া যায়নি।");
            }
            out.flush();
        }

        if (written < 1024 * 1024) {
            tmp.delete();
            throw new Exception("Update file-টা ঠিকমতো নামেনি। আবার চেষ্টা করুন।");
        }
        // SHA-256 check (when version.json provides it): catches any
        // corrupted/truncated part before we even look at the APK.
        String actualSha = PartsUtil.toHex(digest.digest());
        if (!PartsUtil.sha256Matches(info.apkSha256, actualSha)) {
            tmp.delete();
            throw new Exception("Update file-টা মিলছে না (file নষ্ট হয়েছে)। "
                    + "আবার চেষ্টা করুন।");
        }
        if (info.apkSize > 0 && written != info.apkSize) {
            tmp.delete();
            throw new Exception("Update file-টা পুরোপুরি নামেনি। আবার চেষ্টা করুন।");
        }
        // Verify: must be this app, and newer than the installed version.
        PackageInfo archive = ctx.getPackageManager()
                .getPackageArchiveInfo(tmp.getAbsolutePath(), 0);
        if (archive == null || !ctx.getPackageName().equals(archive.packageName)) {
            tmp.delete();
            throw new Exception("Update file-টা এই app-এর নয়। Update বন্ধ করা হলো।");
        }
        long archiveCode = Build.VERSION.SDK_INT >= 28
                ? archive.getLongVersionCode() : archive.versionCode;
        if (archiveCode <= currentVersionCode(ctx)) {
            tmp.delete();
            throw new Exception("এই update-টা নতুন নয়।");
        }
        if (dest.exists()) dest.delete();
        if (!tmp.renameTo(dest)) throw new Exception("Update file save করা যায়নি।");
        return dest;
    }

    /** v2.7: parts download 4-at-a-time in parallel (Mojahid:
     *  update click = automatic fast, no manual download), then
     *  decode in order into the APK. SHA verify after, as before. */
    private static long downloadParts(Info info, OutputStream out,
                                      Progress progress, long startMs)
            throws Exception {
        long total = info.apkSize;
        final long totalFinal = total;
        int nParts = info.apkParts.size();
        java.io.File[] partFiles = new java.io.File[nParts];
        java.util.concurrent.atomic.AtomicLong b64Done =
                new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            java.util.List<java.util.concurrent.Future<?>> futures =
                    new java.util.ArrayList<>();
            for (int i = 0; i < nParts; i++) {
                final int idx = i;
                partFiles[i] = java.io.File.createTempFile(
                        "mrtube-part-" + i + "-", ".b64");
                futures.add(pool.submit(() -> {
                    HttpURLConnection conn = open(info.apkParts.get(idx));
                    int code = conn.getResponseCode();
                    if (code != 200) throw new Exception(
                            "Update-এর " + (idx + 1)
                            + " নম্বর অংশ নামেনি (HTTP " + code
                            + ")। আবার চেষ্টা করুন।");
                    byte[] buf = new byte[128 * 1024];
                    try (InputStream in = conn.getInputStream();
                         OutputStream fo = new FileOutputStream(
                                 partFiles[idx])) {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            fo.write(buf, 0, n);
                            long done = b64Done.addAndGet(n);
                            if (progress != null && totalFinal > 0) {
                                long approx = Math.min(totalFinal,
                                        done * 3 / 4);
                                progress.onProgress(approx, totalFinal,
                                        speed(approx, startMs));
                            }
                        }
                    }
                    return null;
                }));
            }
            for (java.util.concurrent.Future<?> f : futures) {
                try { f.get(); }
                catch (java.util.concurrent.ExecutionException ee) {
                    throw new Exception(String.valueOf(
                            ee.getCause() == null ? ee
                                    : ee.getCause().getMessage()));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        try {
            PartsUtil.Decoder decoder = new PartsUtil.Decoder();
            byte[] buf = new byte[128 * 1024];
            for (java.io.File pf : partFiles) {
                try (InputStream in = new java.io.FileInputStream(pf)) {
                    int n;
                    while ((n = in.read(buf)) > 0)
                        decoder.feed(buf, 0, n, out);
                }
            }
            decoder.finish(out);
            if (progress != null) {
                progress.onProgress(decoder.written(), totalFinal,
                        speed(decoder.written(), startMs));
            }
            return decoder.written();
        } finally {
            for (java.io.File pf : partFiles) {
                try { if (pf != null) pf.delete(); }
                catch (Exception ignored) {}
            }
        }
    }

    private static long downloadDirect(String url, OutputStream out,
                                       Progress progress, long startMs) throws Exception {
        HttpURLConnection conn = open(url);
        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("Update download হয়নি (HTTP " + code + ")।");
        long total = conn.getContentLengthLong();
        long written = 0;
        byte[] buf = new byte[128 * 1024];
        try (InputStream in = conn.getInputStream()) {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                written += n;
                if (progress != null)
                    progress.onProgress(written, total, speed(written, startMs));
            }
        }
        return written;
    }

    private static long downloadB64(String url, OutputStream out,
                                    Progress progress, long startMs) throws Exception {
        HttpURLConnection conn = open(url);
        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("Update download হয়নি (HTTP " + code + ")।");
        long total = PartsUtil.estimateDecodedSize(conn.getContentLengthLong());
        try (InputStream in = conn.getInputStream()) {
            return PartsUtil.decodeStream(in, out, (done) -> {
                if (progress != null)
                    progress.onProgress(done, total, speed(done, startMs));
            });
        }
    }

    private static long speed(long bytes, long startMs) {
        long elapsed = System.currentTimeMillis() - startMs;
        return elapsed <= 0 ? 0 : bytes * 1000 / elapsed;
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "MojahidDownloader");
        conn.setInstanceFollowRedirects(true);
        return conn;
    }

    private static String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }
}
