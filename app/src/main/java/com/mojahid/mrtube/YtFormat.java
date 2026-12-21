package com.mojahid.mrtube;

import java.util.Locale;

/**
 * Pure formatting helpers for the YouTube-style feed cards:
 * Bengali numerals, view counts, relative age, channel avatar initial,
 * small-thumbnail URL. No Android deps — unit-tested on the JVM.
 */
public final class YtFormat {
    private YtFormat() {}

    private static final String[] BN = {"০", "১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯"};

    /** 123 -> "১২৩" (other characters untouched). */
    public static String bnDigits(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') out.append(BN[c - '0']);
            else out.append(c);
        }
        return out.toString();
    }

    public static String bnNum(long n) {
        return bnDigits(String.valueOf(n));
    }

    /**
     * View count the way Mojahid reads it:
     * 950 -> "৯৫০ views", 12_500 -> "১২ হাজার views",
     * 1_200_000 -> "১২ লাখ views", 25_000_000 -> "২.৫ কোটি views".
     * Unknown (<=0) -> "" so the card simply omits it (never fake).
     */
    public static String views(long count) {
        if (count <= 0) return "";
        if (count < 1000) return bnNum(count) + " views";
        if (count < 100_000) return bnNum(Math.round(count / 1000.0)) + " হাজার views";
        if (count < 10_000_000) return bnNum(Math.round(count / 100_000.0)) + " লাখ views";
        double crore = count / 10_000_000.0;
        String v = crore >= 10
                ? String.valueOf(Math.round(crore))
                : String.format(Locale.US, "%.1f", crore).replace(".0", "");
        return bnDigits(v) + " কোটি views";
    }

    /**
     * Relative age in Bengali from an epoch-seconds timestamp.
     * 0/unknown or future -> "" (omitted, never guessed).
     */
    public static String age(long epochSec, long nowMs) {
        if (epochSec <= 0) return "";
        long diffSec = nowMs / 1000 - epochSec;
        if (diffSec < 0) return "";
        if (diffSec < 3600) {
            long m = Math.max(1, diffSec / 60);
            return bnNum(m) + " মিনিট আগে";
        }
        if (diffSec < 86400) return bnNum(diffSec / 3600) + " ঘণ্টা আগে";
        long days = diffSec / 86400;
        if (days < 30) return bnNum(days) + " দিন আগে";
        if (days < 365) return bnNum(days / 30) + " মাস আগে";
        return bnNum(days / 365) + " বছর আগে";
    }

    /** "চ্যানেল • ১২ লাখ views • ৩ দিন আগে" — missing parts omitted. */
    public static String subLine(String channel, long viewCount,
                                 long epochSec, long nowMs) {
        StringBuilder sb = new StringBuilder();
        if (channel != null && !channel.trim().isEmpty()) sb.append(channel.trim());
        String v = views(viewCount);
        if (!v.isEmpty()) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(v);
        }
        String a = age(epochSec, nowMs);
        if (!a.isEmpty()) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(a);
        }
        return sb.toString();
    }

    /** First visible character of the channel name for the round avatar. */
    public static String channelInitial(String channel) {
        if (channel == null) return "▶";
        String t = channel.trim();
        if (t.isEmpty()) return "▶";
        int cp = t.codePointAt(0);
        return new String(Character.toChars(cp)).toUpperCase(Locale.US);
    }

    /** Stable 0..5 bucket so a channel always gets the same avatar colour. */
    public static int channelColorIndex(String channel) {
        if (channel == null || channel.isEmpty()) return 0;
        return Math.abs(channel.hashCode()) % 6;
    }

    /**
     * Small fast thumbnail: YouTube serves mqdefault (320px) for every
     * video — much lighter on slow net than hq/maxres. Non-YouTube or
     * unknown URLs pass through untouched.
     */
    public static String smallThumb(String videoId, String fallbackUrl) {
        if (videoId != null && videoId.matches("[A-Za-z0-9_-]{6,}")) {
            return "https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg";
        }
        return fallbackUrl == null ? "" : fallbackUrl;
    }

    /** Cache key for a search query (case/space-insensitive). */
    public static String queryKey(String query) {
        if (query == null) return "";
        return query.trim().toLowerCase(Locale.US).replaceAll("\\s+", " ");
    }

    /** True when a cached entry is still usable. */
    public static boolean cacheFresh(long savedAtMs, long nowMs, long ttlMs) {
        return savedAtMs > 0 && nowMs - savedAtMs < ttlMs;
    }

    /**
     * Stream-URL expiry: googlevideo URLs carry expire=<epoch>. Cache
     * until 2 min before that, capped at 25 min; unknown -> 10 min.
     */
    public static long streamCacheUntilMs(String streamUrl, long nowMs) {
        long cap = nowMs + 25L * 60 * 1000;
        if (streamUrl != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("[?&]expire=(\\d+)").matcher(streamUrl);
            if (m.find()) {
                try {
                    long until = Long.parseLong(m.group(1)) * 1000 - 120_000;
                    if (until > nowMs) return Math.min(until, cap);
                } catch (NumberFormatException ignored) {}
            }
        }
        return nowMs + 10L * 60 * 1000;
    }
}
