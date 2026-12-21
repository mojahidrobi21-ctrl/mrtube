package com.mojahid.mrtube;

import android.content.Context;
import android.util.Log;

import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

/**
 * YouTube data via yt-dlp — no API key, no sign-in, no ads (direct
 * stream). Search is flat (metadata only) and cached memory+disk for a
 * day, so the feed/search feel instant; stream URLs are cached until
 * shortly before they expire. All methods blocking: call off UI thread.
 */
public final class Yt {
    private Yt() {}

    public static final String FEED_QUERY = "বাংলাদেশ জনপ্রিয় ভিডিও";

    public static class Video {
        public String videoId = "";
        public String title = "";
        public String channel = "";
        public String thumbnail = "";
        public double durationSec = 0;
        public long viewCount = 0;
        public long timestampSec = 0;

        public String url() {
            return "https://www.youtube.com/watch?v=" + videoId;
        }
    }

    public static volatile long lastSearchMs = -1;
    public static volatile long lastStreamMs = -1;
    private static volatile String currentSearchId = null;

    public static String timingsSummary() {
        return "search=" + lastSearchMs + "ms stream=" + lastStreamMs + "ms";
    }

    // ---------------- search + cache ----------------
    private static final long SEARCH_CACHE_MS = 24L * 60 * 60 * 1000;
    private static final ConcurrentHashMap<String, Object[]> SEARCH_MEM =
            new ConcurrentHashMap<>();

    private static File searchCacheFile(Context ctx, String query) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(YtFormat.queryKey(query).getBytes(StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < 12; i++) name.append(String.format("%02x", digest[i]));
        return new File(new File(ctx.getCacheDir(), "search"), name + ".json");
    }

    /** Cached results for this query (null if none / older than 1 day). */
    public static List<Video> cachedSearch(Context ctx, String query) {
        String key = YtFormat.queryKey(query);
        Object[] hit = SEARCH_MEM.get(key);
        if (hit != null && YtFormat.cacheFresh((Long) hit[0],
                System.currentTimeMillis(), SEARCH_CACHE_MS)) {
            @SuppressWarnings("unchecked")
            List<Video> list = (List<Video>) hit[1];
            return list;
        }
        try {
            File f = searchCacheFile(ctx, query);
            if (f.exists() && YtFormat.cacheFresh(f.lastModified(),
                    System.currentTimeMillis(), SEARCH_CACHE_MS)) {
                byte[] buf = new byte[(int) f.length()];
                try (FileInputStream in = new FileInputStream(f)) {
                    int off = 0, n;
                    while ((n = in.read(buf, off, buf.length - off)) > 0) off += n;
                }
                List<Video> list = videosFromJson(
                        new String(buf, StandardCharsets.UTF_8));
                if (!list.isEmpty()) {
                    SEARCH_MEM.put(key, new Object[]{f.lastModified(), list});
                    return list;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static void putSearchCache(Context ctx, String query, List<Video> results) {
        if (results.isEmpty()) return;
        SEARCH_MEM.put(YtFormat.queryKey(query),
                new Object[]{System.currentTimeMillis(), results});
        try {
            File f = searchCacheFile(ctx, query);
            f.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(videosToJson(results).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    /** Cancel the in-flight search (user typed something new). */
    public static void cancelSearch() {
        String id = currentSearchId;
        if (id != null) {
            try { YoutubeDL.getInstance().destroyProcessById(id); }
            catch (Exception ignored) {}
        }
    }

    public static List<Video> search(Context ctx, String query, int limit)
            throws Exception {
        long t0 = System.currentTimeMillis();
        try {
            Engine.ensureBlocking(ctx);
            YoutubeDLRequest req =
                    new YoutubeDLRequest("ytsearch" + limit + ":" + query);
            req.addOption("--dump-single-json");
            req.addOption("--flat-playlist");
            req.addOption("--no-warnings");
            req.addOption("--socket-timeout", 12);
            req.addOption("--retries", 1);
            req.addOption("--extractor-retries", 1);
            String pid = "search-" + System.nanoTime();
            currentSearchId = pid;
            YoutubeDLResponse resp;
            try {
                resp = YoutubeDL.getInstance().execute(req, pid,
                        (Function3<Float, Long, String, Unit>)
                                (pr, eta, line) -> Unit.INSTANCE);
            } finally {
                if (pid.equals(currentSearchId)) currentSearchId = null;
            }
            String out = resp.getOut() == null ? "" : resp.getOut().trim();
            int start = out.indexOf('{');
            if (start < 0) throw new Exception(resp.getErr());
            List<Video> results = parseSearchEntries(new JSONObject(out.substring(start)));
            putSearchCache(ctx, query, results);
            return results;
        } finally {
            lastSearchMs = System.currentTimeMillis() - t0;
            Log.i("MRTube", "search " + lastSearchMs + "ms " + query);
        }
    }

    static List<Video> parseSearchEntries(JSONObject json) {
        List<Video> results = new ArrayList<>();
        JSONArray entries = json.optJSONArray("entries");
        if (entries == null) return results;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null) continue;
            String id = e.optString("id", "");
            if (id.isEmpty()) continue;
            Video v = new Video();
            v.videoId = id;
            v.title = firstNonEmpty(e.optString("title"), "Video");
            v.channel = firstNonEmpty(e.optString("channel"),
                    e.optString("uploader"), e.optString("creator"), "");
            v.durationSec = e.optDouble("duration", 0);
            v.viewCount = e.optLong("view_count", 0);
            v.timestampSec = e.optLong("timestamp",
                    e.optLong("release_timestamp", 0));
            if (v.timestampSec <= 0) {
                String ud = e.optString("upload_date", "");
                if (ud.length() == 8) {
                    try {
                        java.text.SimpleDateFormat sdf =
                                new java.text.SimpleDateFormat("yyyyMMdd",
                                        java.util.Locale.US);
                        v.timestampSec = sdf.parse(ud).getTime() / 1000;
                    } catch (Exception ignored) {}
                }
            }
            v.thumbnail = YtFormat.smallThumb(id, "");
            results.add(v);
        }
        return results;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    public static String videosToJson(List<Video> list) {
        JSONArray arr = new JSONArray();
        for (Video v : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", v.videoId);
                o.put("title", v.title);
                o.put("channel", v.channel);
                o.put("thumbnail", v.thumbnail);
                o.put("duration", v.durationSec);
                o.put("views", v.viewCount);
                o.put("ts", v.timestampSec);
            } catch (Exception ignored) {}
            arr.put(o);
        }
        return arr.toString();
    }

    public static List<Video> videosFromJson(String json) {
        List<Video> out = new ArrayList<>();
        if (json == null) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Video v = new Video();
                v.videoId = o.optString("id", "");
                v.title = o.optString("title", "Video");
                v.channel = o.optString("channel", "");
                v.thumbnail = o.optString("thumbnail", "");
                v.durationSec = o.optDouble("duration", 0);
                v.viewCount = o.optLong("views", 0);
                v.timestampSec = o.optLong("ts", 0);
                if (!v.videoId.isEmpty()) out.add(v);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** Warm the home feed cache in the background at app start. */
    private static final ExecutorService PREFETCH =
            Executors.newSingleThreadExecutor();

    public static void prefetchFeed(Context ctx) {
        Context app = ctx.getApplicationContext();
        PREFETCH.execute(() -> {
            try {
                if (cachedSearch(app, FEED_QUERY) == null) {
                    search(app, FEED_QUERY, 10);
                }
            } catch (Exception ignored) {}
        });
    }

    // ---------------- stream URLs ----------------
    private static final ConcurrentHashMap<String, Object[]> STREAM_MEM =
            new ConcurrentHashMap<>();

    /** Progressive video+audio stream (≤720p), cached until near expiry. */
    public static String streamUrl(Context ctx, String url) throws Exception {
        return streamUrl(ctx, url, false);
    }

    /** Audio-only stream for 🎵 Audio only / background listening. */
    public static String audioStreamUrl(Context ctx, String url) throws Exception {
        return streamUrl(ctx, url, true);
    }

    private static String streamUrl(Context ctx, String url, boolean audioOnly)
            throws Exception {
        long t0 = System.currentTimeMillis();
        try {
            String key = (audioOnly ? "a:" : "v:") + url;
            Object[] hit = STREAM_MEM.get(key);
            if (hit != null && System.currentTimeMillis() < (Long) hit[0]) {
                return (String) hit[1];
            }
            Engine.ensureBlocking(ctx);
            YoutubeDLRequest req = new YoutubeDLRequest(url);
            req.addOption("-g");
            if (audioOnly) {
                req.addOption("-f", "ba[ext=m4a]/ba/b");
            } else {
                // Progressive muxed first: plays immediately, no merge wait.
                req.addOption("-f",
                        "b[height<=720][vcodec!=none][acodec!=none]"
                                + "/b[height<=480][vcodec!=none][acodec!=none]"
                                + "/b[vcodec!=none][acodec!=none]/b");
            }
            req.addOption("--no-playlist");
            req.addOption("--no-warnings");
            req.addOption("--socket-timeout", 12);
            req.addOption("--retries", 1);
            req.addOption("--extractor-retries", 1);
            req.addOption("--extractor-args",
                    "youtube:player_client=default,-web_embedded");
            YoutubeDLResponse resp = YoutubeDL.getInstance().execute(req);
            String out = resp.getOut() == null ? "" : resp.getOut().trim();
            for (String line : out.split("\n")) {
                String t = line.trim();
                if (t.startsWith("http")) {
                    STREAM_MEM.put(key, new Object[]{
                            YtFormat.streamCacheUntilMs(t,
                                    System.currentTimeMillis()), t});
                    return t;
                }
            }
            throw new Exception(resp.getErr());
        } finally {
            lastStreamMs = System.currentTimeMillis() - t0;
            Log.i("MRTube", "stream " + lastStreamMs + "ms " + url);
        }
    }

    public interface DownloadProgress {
        void onProgress(float percent, String line);
    }

    /**
     * Simple in-app download (progressive ≤720p MP4, or M4A audio) into
     * the given folder. Blocking; progress via callback. Returns the
     * output file path yt-dlp reports, or null.
     */
    public static String download(Context ctx, Video video, boolean audioOnly,
                                  File outDir, DownloadProgress progress)
            throws Exception {
        Engine.ensureBlocking(ctx);
        if (!outDir.exists()) outDir.mkdirs();
        YoutubeDLRequest req = new YoutubeDLRequest(video.url());
        if (audioOnly) {
            req.addOption("-f", "ba[ext=m4a]/ba/b");
        } else {
            req.addOption("-f",
                    "b[height<=720][vcodec!=none][acodec!=none]"
                            + "/b[vcodec!=none][acodec!=none]/b");
        }
        req.addOption("--no-playlist");
        req.addOption("--no-warnings");
        req.addOption("--socket-timeout", 20);
        req.addOption("--retries", 3);
        req.addOption("--extractor-retries", 2);
        req.addOption("--continue");
        req.addOption("--extractor-args",
                "youtube:player_client=default,-web_embedded");
        req.addOption("-o", new File(outDir,
                "%(title).80s [%(id)s].%(ext)s").getAbsolutePath());
        req.addOption("--print", "after_move:filepath");
        String[] result = {null};
        YoutubeDLResponse resp = YoutubeDL.getInstance().execute(req,
                "dl-" + System.nanoTime(),
                (Function3<Float, Long, String, Unit>) (pr, eta, line) -> {
                    if (progress != null) progress.onProgress(pr, line);
                    return Unit.INSTANCE;
                });
        String out = resp.getOut() == null ? "" : resp.getOut().trim();
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.startsWith("/") && new File(t).exists()) result[0] = t;
        }
        return result[0];
    }
}
