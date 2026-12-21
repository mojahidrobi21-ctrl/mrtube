package com.mojahid.mrtube;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thumbnail loader: memory LRU + disk cache, decode off the UI thread.
 * Small mqdefault images only, so the feed is light on slow net and
 * reopening shows pictures instantly.
 */
final class Img {
    private Img() {}

    private static final Map<String, Bitmap> MEM =
            new java.util.LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) {
                    return size() > 96;
                }
            };
    private static final ExecutorService BG = Executors.newFixedThreadPool(6);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    static void load(Context ctx, String url, ImageView into) {
        if (url == null || url.isEmpty()) return;
        into.setTag(url);
        synchronized (MEM) {
            Bitmap hit = MEM.get(url);
            if (hit != null) {
                into.setImageBitmap(hit);
                return;
            }
        }
        Context app = ctx.getApplicationContext();
        BG.execute(() -> {
            Bitmap bmp = loadBlocking(app, url);
            if (bmp == null) return;
            synchronized (MEM) { MEM.put(url, bmp); }
            UI.post(() -> {
                if (url.equals(into.getTag())) into.setImageBitmap(bmp);
            });
        });
    }

    /** Round channel logo; initial-letter fallback stays if it fails. */
    static void loadCircle(Context ctx, String url, ImageView into) {
        if (url == null || url.isEmpty()) return;
        into.setTag(url);
        synchronized (MEM) {
            Bitmap hit = MEM.get("c:" + url);
            if (hit != null) { into.setImageBitmap(hit); return; }
        }
        Context app = ctx.getApplicationContext();
        BG.execute(() -> {
            Bitmap bmp = loadBlocking(app, url);
            if (bmp == null) return;
            Bitmap circle = circleCrop(bmp);
            synchronized (MEM) { MEM.put("c:" + url, circle); }
            UI.post(() -> {
                if (url.equals(into.getTag())) into.setImageBitmap(circle);
            });
        });
    }

    static Bitmap circleCrop(Bitmap src) {
        int size = Math.min(src.getWidth(), src.getHeight());
        Bitmap out = Bitmap.createBitmap(size, size,
                Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(out);
        android.graphics.Paint paint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        android.graphics.Path path = new android.graphics.Path();
        path.addCircle(size / 2f, size / 2f, size / 2f,
                android.graphics.Path.Direction.CW);
        canvas.clipPath(path);
        canvas.drawBitmap(src, new android.graphics.Rect(
                (src.getWidth() - size) / 2,
                (src.getHeight() - size) / 2,
                (src.getWidth() + size) / 2,
                (src.getHeight() + size) / 2),
                new android.graphics.Rect(0, 0, size, size), paint);
        return out;
    }

    private static Bitmap loadBlocking(Context ctx, String url) {
        try {
            File f = cacheFile(ctx, url);
            if (f.exists()) {
                try (InputStream in = new FileInputStream(f)) {
                    Bitmap b = BitmapFactory.decodeStream(in);
                    if (b != null) return b;
                }
            }
            HttpURLConnection conn =
                    (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "MRTube/1.0");
            try (InputStream in = conn.getInputStream()) {
                byte[] data = readAll(in);
                Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
                if (b != null) {
                    f.getParentFile().mkdirs();
                    try (FileOutputStream out = new FileOutputStream(f)) {
                        out.write(data);
                    }
                }
                return b;
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] tmp = new byte[8192];
        int n;
        while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
        return buf.toByteArray();
    }

    private static File cacheFile(Context ctx, String url) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(url.getBytes(StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < 12; i++) name.append(String.format("%02x", digest[i]));
        return new File(new File(ctx.getCacheDir(), "thumbs"), name + ".jpg");
    }
}
