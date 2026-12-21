package com.mojahid.mrtube;

/** Pure seek-bar math (unit tested): progress <-> position, swipe
 *  scrubbing, and time labels for the drag preview. */
public final class SeekMath {
    private SeekMath() {}

    public static final int MAX = 1000;

    public static int progressFor(long posMs, long durMs) {
        if (durMs <= 0) return 0;
        long p = Math.max(0, Math.min(posMs, durMs));
        return (int) (p * MAX / durMs);
    }

    public static long positionFor(int progress, long durMs) {
        if (durMs <= 0) return 0;
        int p = Math.max(0, Math.min(progress, MAX));
        return durMs * p / MAX;
    }

    /** Horizontal finger drag across the video: full width = whole
     *  duration, clamped to [0, dur]. */
    public static long swipePosition(long startPosMs, float dxPx,
                                     int widthPx, long durMs) {
        if (durMs <= 0 || widthPx <= 0) return Math.max(0, startPosMs);
        long delta = (long) (dxPx / widthPx * durMs);
        return Math.max(0, Math.min(startPosMs + delta, durMs));
    }

    public static String fmtTime(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) return h + ":" + pad(m) + ":" + pad(sec);
        return m + ":" + pad(sec);
    }

    private static String pad(long v) {
        return v < 10 ? "0" + v : "" + v;
    }

    /** "+0:30" / "-1:05" delta label for the drag preview. */
    public static String fmtDelta(long deltaMs) {
        return (deltaMs >= 0 ? "+" : "-") + fmtTime(Math.abs(deltaMs));
    }
}
