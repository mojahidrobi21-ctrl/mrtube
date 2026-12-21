package com.mojahid.mrtube;

import org.json.JSONObject;

import java.util.List;

/** JVM unit checks: YtFormat, search parsing, errors, parts. */
public class Tests {
    private static int passed = 0, failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) passed++;
        else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    private static void eq(String name, Object a, Object b) {
        check(name + " [" + a + " vs " + b + "]",
                a == null ? b == null : a.equals(b));
    }

    public static void main(String[] args) throws Exception {
        // Bengali numerals / views / age
        eq("bnDigits", YtFormat.bnDigits("2026"), "২০২৬");
        eq("views lakh", YtFormat.views(1_200_000), "১২ লাখ views");
        eq("views hajar", YtFormat.views(12_500), "১৩ হাজার views");
        eq("views unknown", YtFormat.views(0), "");
        long now = 1_700_000_000_000L;
        eq("age days", YtFormat.age(now / 1000 - 3 * 86400, now), "৩ দিন আগে");
        eq("age unknown", YtFormat.age(0, now), "");
        eq("subLine", YtFormat.subLine("চ্যানেল", 1_200_000,
                now / 1000 - 3 * 86400, now),
                "চ্যানেল • ১২ লাখ views • ৩ দিন আগে");
        eq("subLine channel only", YtFormat.subLine("চ্যানেল", 0, 0, now), "চ্যানেল");
        eq("initial", YtFormat.channelInitial("বাংলা গান"), "ব");
        eq("initial empty", YtFormat.channelInitial(""), "▶");
        check("color index stable",
                YtFormat.channelColorIndex("abc")
                        == YtFormat.channelColorIndex("abc"));
        eq("smallThumb", YtFormat.smallThumb("aqz-KE-bpKQ", ""),
                "https://i.ytimg.com/vi/aqz-KE-bpKQ/mqdefault.jpg");
        eq("queryKey", YtFormat.queryKey("  Bangla   Gaan "), "bangla gaan");
        check("cacheFresh", YtFormat.cacheFresh(now - 1000, now, 5000));
        check("cacheStale", !YtFormat.cacheFresh(now - 9000, now, 5000));
        long until = YtFormat.streamCacheUntilMs(
                "https://x.googlevideo.com/v?expire=1700003600", now);
        check("stream expiry capped", until <= now + 25L * 60 * 1000
                && until > now);

        // Search parsing (flat entries, channel name kept)
        String json = "{\"entries\":["
                + "{\"id\":\"abc123XYZ_-\",\"title\":\"গান\","
                + "\"channel\":\"চ্যানেল নাম\",\"duration\":245,"
                + "\"view_count\":1200000,\"timestamp\":1699740800},"
                + "{\"id\":\"\",\"title\":\"bad\"},"
                + "{\"id\":\"def456\",\"title\":\"ওয়াজ\","
                + "\"uploader\":\"Uploader Name\",\"upload_date\":\"20231101\"}]}";
        List<Yt.Video> results = Yt.parseSearchEntries(new JSONObject(json));
        eq("search count", results.size(), 2);
        eq("search channel", results.get(0).channel, "চ্যানেল নাম");
        eq("search url", results.get(0).url(),
                "https://www.youtube.com/watch?v=abc123XYZ_-");
        eq("search uploader fallback", results.get(1).channel, "Uploader Name");
        check("search upload_date parsed", results.get(1).timestampSec > 0);
        eq("search thumb", results.get(0).thumbnail,
                "https://i.ytimg.com/vi/abc123XYZ_-/mqdefault.jpg");

        // Video list JSON round-trip (history/favorites/cache)
        String round = Yt.videosToJson(results);
        List<Yt.Video> back = Yt.videosFromJson(round);
        eq("roundtrip count", back.size(), 2);
        eq("roundtrip title", back.get(0).title, "গান");
        eq("roundtrip views", back.get(0).viewCount, 1200000L);
        check("roundtrip empty", Yt.videosFromJson(null).isEmpty());
        check("roundtrip garbage", Yt.videosFromJson("not json").isEmpty());

        // Errors in Bengali, never fake
        check("err private", Errors.friendly("This video is private")
                .contains("private"));
        check("err 403", Errors.friendly("HTTP Error 403: Forbidden")
                .contains("403"));
        check("err network", Errors.friendly("Connection timed out")
                .contains("Internet"));
        check("err empty", Errors.friendly("").contains("সমস্যা"));

        // Parts (update) helpers
        check("parts valid", PartsUtil.isValidParts(
                java.util.Arrays.asList("https://a/1", "https://a/2")));
        check("parts invalid empty",
                !PartsUtil.isValidParts(new java.util.ArrayList<>()));
        check("sha match", PartsUtil.sha256Matches("AB12", "ab12"));
        check("sha mismatch", !PartsUtil.sha256Matches("ab12", "cd34"));

        System.out.println("Tests: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
