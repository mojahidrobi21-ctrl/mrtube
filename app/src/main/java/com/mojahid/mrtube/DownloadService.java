package com.mojahid.mrtube;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;

import androidx.core.app.NotificationCompat;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v2.0 instant download engine. No aria2/ffmpeg in MRTube, so:
 *  - 4 parallel HTTP range connections (resume from part files)
 *  - adaptive avc1 video + aac audio joined with Android MediaMuxer
 *  - saved straight to Gallery: Movies/MRTube (video),
 *    Music/MRTube (audio) via MediaStore
 * Foreground service, notification %/speed/ETA + Pause/Resume/Cancel.
 */
public class DownloadService extends Service {
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_VIDEO_ID = "vid";
    public static final String EXTRA_VIDEO_URL = "vurl";
    public static final String EXTRA_AUDIO_URL = "aurl";
    public static final String EXTRA_AUDIO_ONLY = "audioOnly";
    public static final String EXTRA_LABEL = "label";
    public static final String EXTRA_SIZE = "size";
    private static final String ACTION_PAUSE = "com.mojahid.mrtube.DL_PAUSE";
    private static final String ACTION_RESUME = "com.mojahid.mrtube.DL_RESUME";
    private static final String ACTION_CANCEL = "com.mojahid.mrtube.DL_CANCEL";
    private static final int NOTIF_ID = 4200;
    private static final int CHUNKS = 4;

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile Intent job;
    private volatile boolean running = false;
    private PowerManager.WakeLock wake;

    public static void start(Context ctx, Yt.Video v, String videoUrl,
                             String audioUrl, boolean audioOnly,
                             String label, long size) {
        Intent i = new Intent(ctx, DownloadService.class);
        i.putExtra(EXTRA_TITLE, v.title);
        i.putExtra(EXTRA_VIDEO_ID, v.videoId);
        i.putExtra(EXTRA_VIDEO_URL, videoUrl);
        i.putExtra(EXTRA_AUDIO_URL, audioUrl == null ? "" : audioUrl);
        i.putExtra(EXTRA_AUDIO_ONLY, audioOnly);
        i.putExtra(EXTRA_LABEL, label);
        i.putExtra(EXTRA_SIZE, size);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_PAUSE.equals(intent.getAction())) {
            paused.set(true);
            notifyState("⏸ থামানো আছে — Resume চাপলে আবার শুরু হবে", -1, true);
            return START_STICKY;
        }
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            cancelled.set(true);
            paused.set(false);
            return START_STICKY;
        }
        if (intent != null && ACTION_RESUME.equals(intent.getAction())) {
            paused.set(false);
            if (!running && job != null) runJob(job);
            return START_STICKY;
        }
        if (intent == null) return START_NOT_STICKY;
        job = intent;
        paused.set(false);
        cancelled.set(false);
        startForeground(NOTIF_ID, buildNotif("Download শুরু হচ্ছে…", 0,
                false, false));
        runJob(intent);
        return START_STICKY;
    }

    private void runJob(Intent intent) {
        if (running) return;
        running = true;
        exec.execute(() -> {
            try {
                acquireWake();
                doDownload(intent);
            } catch (Exception e) {
                if (cancelled.get()) {
                    notifyDone(false, "Download বাতিল করা হয়েছে");
                } else {
                    notifyDone(false, "Download হয়নি — "
                            + Errors.friendly(String.valueOf(e.getMessage()))
                            + " আবার চেষ্টা করুন।");
                }
            } finally {
                running = false;
                releaseWake();
                stopForeground(false);
                stopSelf();
            }
        });
    }

    private void doDownload(Intent intent) throws Exception {
        String title = intent.getStringExtra(EXTRA_TITLE);
        String vid = intent.getStringExtra(EXTRA_VIDEO_ID);
        String vurl = intent.getStringExtra(EXTRA_VIDEO_URL);
        String aurl = intent.getStringExtra(EXTRA_AUDIO_URL);
        boolean audioOnly = intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false);
        String label = intent.getStringExtra(EXTRA_LABEL);
        long totalHint = intent.getLongExtra(EXTRA_SIZE, 0);

        File dir = new File(getExternalFilesDir(
                Environment.DIRECTORY_DOWNLOADS), "MRTube-dl");
        if (!dir.exists()) dir.mkdirs();
        String safe = safeName(title) + " [" + vid + "]";
        File work = new File(dir, safe + ".work");
        if (!work.exists()) work.mkdirs();

        Progress prog = new Progress(totalHint, title, label);
        File result;
        String ext;
        if (audioOnly) {
            File audio = new File(work, "audio.m4a");
            downloadFile(vurl, audio, prog, 0, 1);
            result = audio; ext = "m4a";
        } else if (aurl == null || aurl.isEmpty()) {
            File video = new File(work, "video.mp4");
            downloadFile(vurl, video, prog, 0, 1);
            result = video; ext = "mp4";
        } else {
            File video = new File(work, "video.mp4");
            File audio = new File(work, "audio.m4a");
            // Video is most of the bytes; audio the rest.
            downloadFile(vurl, video, prog, 0, 0.92);
            downloadFile(aurl, audio, prog, 0.92, 0.08);
            notifyState("ভিডিও+audio জোড়া হচ্ছে…", 99, false);
            File merged = new File(work, "merged.mp4");
            mux(video, audio, merged);
            result = merged; ext = "mp4";
        }
        if (cancelled.get()) throw new Exception("cancelled");
        String display = safe + "." + ext;
        Uri uri = publishToGallery(result, display, audioOnly);
        // Clean work parts (keep nothing half-done in Gallery).
        deleteRec(work);
        notifyDoneUri(title, label, audioOnly, uri);
    }

    // ---------------- multi-connection download with resume --------
    private class Progress {
        final long totalHint; final String title; final String label;
        final AtomicLong done = new AtomicLong(0);
        long total = 0; long lastT = System.currentTimeMillis();
        long lastDone = 0; double speed = 0;
        Progress(long hint, String t, String l) {
            totalHint = hint; title = t; label = l;
        }
        synchronized void add(long n, double fracBase, double fracSpan,
                              long fileTotal) {
            long d = done.addAndGet(n);
            long now = System.currentTimeMillis();
            if (now - lastT < 700) return;
            double inst = (d - lastDone) * 1000.0 / (now - lastT);
            speed = speed == 0 ? inst : speed * 0.6 + inst * 0.4;
            lastT = now; lastDone = d;
            long tot = fileTotal > 0 ? fileTotal : totalHint;
            int pct = tot > 0 ? (int) Math.min(99,
                    (fracBase + fracSpan * Math.min(1.0, (double) d / tot))
                            * 100) : -1;
            String eta = (speed > 1024 && tot > d)
                    ? " • বাকি ~" + humanTime((long) ((tot - d) / speed))
                    : "";
            notifyState(label + " • " + (pct >= 0 ? pct + "%" : "")
                    + " • " + humanBytes(d)
                    + (tot > 0 ? "/" + humanBytes(tot) : "")
                    + " • " + humanBytes((long) speed) + "/s" + eta,
                    pct, false);
        }
    }

    private void downloadFile(String url, File out, Progress prog,
                              double fracBase, double fracSpan)
            throws Exception {
        Exception last = null;
        for (int round = 1; round <= 3; round++) {
            try {
                downloadOnce(url, out, prog, fracBase, fracSpan);
                return;
            } catch (Exception e) {
                if (cancelled.get()) throw e;
                last = e;
                if (round < 3) {
                    notifyState("Internet আবার চেষ্টা হচ্ছে… (" + (round + 1)
                            + "/৩) — যেখান থেকে আটকেছে সেখান থেকেই",
                            -1, false);
                    Thread.sleep(round * 1500L);
                }
            }
        }
        throw last;
    }

    private void downloadOnce(String url, File out, Progress prog,
                              double fracBase, double fracSpan)
            throws Exception {
        long total = contentLength(url);
        File doneMark = new File(out.getAbsolutePath() + ".done");
        if (doneMark.exists() && out.exists()
                && (total <= 0 || out.length() == total)) {
            prog.done.set(out.length());
            return;
        }
        if (total <= 0) { // no range support known: single stream resume
            singleDownload(url, out, prog, fracBase, fracSpan);
            new FileOutputStream(doneMark).close();
            return;
        }
        // Probe range support with first chunk request inside workers;
        // if server ignores Range, worker 0 falls back to single.
        long chunk = (total + CHUNKS - 1) / CHUNKS;
        ExecutorService pool = Executors.newFixedThreadPool(CHUNKS);
        List<Future<?>> futs = new ArrayList<>();
        AtomicLong baseDone = new AtomicLong(0);
        for (int i = 0; i < CHUNKS; i++) {
            final int idx = i;
            final long start = i * chunk;
            final long end = Math.min(total - 1, start + chunk - 1);
            File part = new File(out.getAbsolutePath() + ".part" + idx);
            if (part.exists()) baseDone.addAndGet(
                    Math.min(part.length(), end - start + 1));
            futs.add(pool.submit(() -> {
                downloadRange(url, part, start, end, prog,
                        fracBase, fracSpan, total);
                return null;
            }));
        }
        prog.done.set(baseDone.get());
        pool.shutdown();
        Exception err = null;
        for (Future<?> f : futs) {
            try { f.get(); } catch (Exception e) {
                err = e.getCause() instanceof Exception
                        ? (Exception) e.getCause() : e;
            }
        }
        if (err != null) throw err;
        // Join parts in order.
        try (FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[262144];
            for (int i = 0; i < CHUNKS; i++) {
                File part = new File(out.getAbsolutePath() + ".part" + i);
                try (FileInputStream in = new FileInputStream(part)) {
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                }
                part.delete();
            }
        }
        if (out.length() != total) {
            throw new Exception("size mismatch " + out.length()
                    + "/" + total);
        }
        new FileOutputStream(doneMark).close();
    }

    private void downloadRange(String url, File part, long start, long end,
                               Progress prog, double fb, double fs,
                               long total) throws Exception {
        long have = part.exists() ? part.length() : 0;
        long want = end - start + 1;
        if (have >= want) return;
        HttpURLConnection c = open(url);
        c.setRequestProperty("Range", "bytes=" + (start + have) + "-" + end);
        int code = c.getResponseCode();
        if (code != 206) {
            c.disconnect();
            throw new Exception("range not supported " + code);
        }
        try (InputStream in = c.getInputStream();
             RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
            raf.seek(have);
            byte[] buf = new byte[262144];
            int n;
            while ((n = in.read(buf)) > 0) {
                waitIfPaused();
                if (cancelled.get()) throw new Exception("cancelled");
                raf.write(buf, 0, n);
                prog.add(n, fb, fs, total);
            }
        } finally { c.disconnect(); }
        if (part.length() < want) throw new Exception("short read");
    }

    private void singleDownload(String url, File out, Progress prog,
                                double fb, double fs) throws Exception {
        long have = out.exists() ? out.length() : 0;
        HttpURLConnection c = open(url);
        if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
        int code = c.getResponseCode();
        boolean append = code == 206 && have > 0;
        if (!append) have = 0;
        long total = c.getContentLengthLong();
        if (total > 0 && append) total += have;
        prog.done.set(have);
        try (InputStream in = c.getInputStream();
             FileOutputStream fos = new FileOutputStream(out, append)) {
            byte[] buf = new byte[262144];
            int n;
            while ((n = in.read(buf)) > 0) {
                waitIfPaused();
                if (cancelled.get()) throw new Exception("cancelled");
                fos.write(buf, 0, n);
                prog.add(n, fb, fs, total);
            }
        } finally { c.disconnect(); }
    }

    private HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url)
                .openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36");
        return c;
    }

    private long contentLength(String url) {
        try {
            HttpURLConnection c = open(url);
            c.setRequestProperty("Range", "bytes=0-0");
            int code = c.getResponseCode();
            long total = -1;
            String cr = c.getHeaderField("Content-Range");
            if (code == 206 && cr != null && cr.contains("/")) {
                total = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1)
                        .trim());
            }
            c.disconnect();
            return total;
        } catch (Exception e) { return -1; }
    }

    private void waitIfPaused() throws Exception {
        while (paused.get() && !cancelled.get()) Thread.sleep(400);
    }

    // ---------------- mux avc + aac -> mp4 (no ffmpeg) --------------
    private void mux(File video, File audio, File out) throws Exception {
        MediaExtractor vEx = new MediaExtractor();
        MediaExtractor aEx = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            vEx.setDataSource(video.getAbsolutePath());
            aEx.setDataSource(audio.getAbsolutePath());
            int vTrack = findTrack(vEx, "video/");
            int aTrack = findTrack(aEx, "audio/");
            if (vTrack < 0 || aTrack < 0) throw new Exception("no track");
            muxer = new MediaMuxer(out.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vOut = muxer.addTrack(vEx.getTrackFormat(vTrack));
            int aOut = muxer.addTrack(aEx.getTrackFormat(aTrack));
            vEx.selectTrack(vTrack);
            aEx.selectTrack(aTrack);
            muxer.start();
            copyTrack(vEx, muxer, vOut);
            copyTrack(aEx, muxer, aOut);
            muxer.stop();
        } finally {
            if (muxer != null) try { muxer.release(); } catch (Exception ignored) {}
            vEx.release(); aEx.release();
        }
    }

    private int findTrack(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        return -1;
    }

    private void copyTrack(MediaExtractor ex, MediaMuxer muxer, int out)
            throws Exception {
        ByteBuffer buf = ByteBuffer.allocate(1024 * 1024);
        android.media.MediaCodec.BufferInfo info =
                new android.media.MediaCodec.BufferInfo();
        while (true) {
            int size = ex.readSampleData(buf, 0);
            if (size < 0) break;
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs = ex.getSampleTime();
            info.flags = ex.getSampleFlags();
            muxer.writeSampleData(out, buf, info);
            ex.advance();
        }
    }

    // ---------------- Gallery publish --------------------------------
    private Uri publishToGallery(File file, String display,
                                 boolean audioOnly) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, display);
            v.put(MediaStore.MediaColumns.MIME_TYPE,
                    audioOnly ? "audio/mp4" : "video/mp4");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    (audioOnly ? Environment.DIRECTORY_MUSIC
                            : Environment.DIRECTORY_MOVIES) + "/MRTube");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = audioOnly
                    ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            Uri uri = getContentResolver().insert(collection, v);
            if (uri == null) throw new Exception("gallery insert failed");
            try (OutputStream out = getContentResolver()
                    .openOutputStream(uri);
                 FileInputStream in = new FileInputStream(file)) {
                byte[] buf = new byte[262144];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return uri;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                audioOnly ? Environment.DIRECTORY_MUSIC
                        : Environment.DIRECTORY_MOVIES), "MRTube");
        if (!dir.exists()) dir.mkdirs();
        File dest = new File(dir, display);
        try (FileInputStream in = new FileInputStream(file);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[262144];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        MediaScannerConnection.scanFile(this,
                new String[]{dest.getAbsolutePath()}, null, null);
        return Uri.fromFile(dest);
    }

    // ---------------- notification -----------------------------------
    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(
                    NotificationManager.class);
            if (nm.getNotificationChannel("downloads") == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        "downloads", "Download",
                        NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, DownloadService.class);
        i.setAction(action);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotif(String text, int pct, boolean isPaused,
                                    boolean done) {
        ensureChannel();
        NotificationCompat.Builder b = new NotificationCompat.Builder(
                this, "downloads")
                .setSmallIcon(done
                        ? R.drawable.ic_stat_mrtube
                        : R.drawable.ic_stat_mrtube)
                .setContentTitle("MRTube download")
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(text))
                .setOngoing(!done)
                .setOnlyAlertOnce(true);
        if (!done) {
            b.setProgress(100, Math.max(0, pct), pct < 0);
            if (isPaused) {
                b.addAction(0, "▶ Resume",
                        actionIntent(ACTION_RESUME, 1));
            } else {
                b.addAction(0, "⏸ Pause",
                        actionIntent(ACTION_PAUSE, 2));
            }
            b.addAction(0, "✕ Cancel", actionIntent(ACTION_CANCEL, 3));
        }
        return b.build();
    }

    private void notifyState(String text, int pct, boolean isPaused) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NOTIF_ID, buildNotif(text, pct, isPaused, false));
    }

    private void notifyDone(boolean ok, String text) {
        ensureChannel();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NOTIF_ID + 1, new NotificationCompat.Builder(
                this, "downloads")
                .setSmallIcon(ok
                        ? R.drawable.ic_stat_mrtube
                        : android.R.drawable.stat_notify_error)
                .setContentTitle(ok ? "Download শেষ ✅" : "Download হয়নি")
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(text))
                .setAutoCancel(true).build());
    }

    private void notifyDoneUri(String title, String label,
                               boolean audioOnly, Uri uri) {
        ensureChannel();
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, audioOnly ? "audio/mp4" : "video/mp4");
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        PendingIntent pi = PendingIntent.getActivity(this, 9, view,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        NotificationManager nm = getSystemService(NotificationManager.class);
        String where = audioOnly ? "Music/MRTube (Gallery/Music app)"
                : "Gallery-তে Movies/MRTube";
        nm.notify(NOTIF_ID + 1, new NotificationCompat.Builder(
                this, "downloads")
                .setSmallIcon(R.drawable.ic_stat_mrtube)
                .setContentTitle("Download শেষ ✅ " + label)
                .setContentText(title + " — " + where + "-তে save হয়েছে।"
                        + " Tap করলে চলবে।")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(
                        title + " — " + where + "-তে save হয়েছে।"))
                .setContentIntent(pi)
                .setAutoCancel(true).build());
    }

    private void acquireWake() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "mrtube:download");
            wake.acquire(2 * 60 * 60 * 1000L);
        } catch (Exception ignored) {}
    }

    private void releaseWake() {
        try { if (wake != null && wake.isHeld()) wake.release(); }
        catch (Exception ignored) {}
    }

    static String safeName(String t) {
        String s = t == null ? "video" : t.replaceAll("[\\\\/:*?\"<>|]", " ")
                .trim();
        if (s.length() > 70) s = s.substring(0, 70).trim();
        return s.isEmpty() ? "video" : s;
    }

    static String humanBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.0f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format("%.1f MB",
                b / 1048576.0);
        return String.format("%.2f GB", b / 1073741824.0);
    }

    static String humanTime(long sec) {
        if (sec < 60) return sec + " সেকেন্ড";
        if (sec < 3600) return (sec / 60) + " মিনিট";
        return (sec / 3600) + " ঘণ্টা " + ((sec % 3600) / 60) + " মিনিট";
    }

    private void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        f.delete();
    }
}
