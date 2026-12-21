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


        // Innertube parsers (fast path)
        eq("suggest parse", Innertube.parseSuggest(
                "[\"rito\",[\"rito riba\",\"rito riba song\"]]").size(), 2);
        check("suggest garbage", Innertube.parseSuggest("x").isEmpty());
        eq("duration hms", Innertube.parseDuration("1:02:03"), 3723.0);
        eq("views text", Innertube.parseViews("16,421,425 views"), 16421425L);
        eq("views short", Innertube.parseViews("1.6M views"), 1600000L);
        check("age parse", Innertube.parseAge("3 days ago", 1700000000L)
                == 1700000000L - 3 * 86400);
        eq("videoId watch", Innertube.videoIdOf(
                "https://www.youtube.com/watch?v=aqz-KE-bpKQ&t=5"),
                "aqz-KE-bpKQ");
        eq("videoId shorts", Innertube.videoIdOf(
                "https://youtube.com/shorts/abc123XYZ_-"), "abc123XYZ_-");
        String searchJson = "{\"contents\":[{\"videoRenderer\":{"
                + "\"videoId\":\"vid12345678\","
                + "\"title\":{\"runs\":[{\"text\":\"গান \"},"
                + "{\"text\":\"নাম\"}]},"
                + "\"longBylineText\":{\"runs\":[{\"text\":\"চ্যানেল\"}]},"
                + "\"lengthText\":{\"simpleText\":\"3:16\"},"
                + "\"viewCountText\":{\"simpleText\":\"1,234,567 views\"},"
                + "\"publishedTimeText\":{\"simpleText\":\"2 weeks ago\"}}}]}";
        List<Innertube.Item> items =
                Innertube.parseItems(new JSONObject(searchJson), 10);
        eq("innertube items", items.size(), 1);
        eq("innertube title", items.get(0).title, "গান নাম");
        eq("innertube channel", items.get(0).channel, "চ্যানেল");
        eq("innertube duration", items.get(0).durationSec, 196.0);
        String playerJson = "{\"playabilityStatus\":{\"status\":\"OK\"},"
                + "\"streamingData\":{\"expiresInSeconds\":\"21540\","
                + "\"formats\":[{\"itag\":18,\"height\":360,"
                + "\"url\":\"https://v/18\"},{\"itag\":22,\"height\":720,"
                + "\"url\":\"https://v/22\"}],"
                + "\"adaptiveFormats\":[{\"mimeType\":\"audio/mp4\","
                + "\"bitrate\":128000,\"url\":\"https://v/a\"}]}}";
        eq("player picks 360 low-first", Innertube.parsePlayer(
                new JSONObject(playerJson), false).url, "https://v/18");
        eq("player audio", Innertube.parsePlayer(
                new JSONObject(playerJson), true).url, "https://v/a");
        check("player bot-blocked null", Innertube.parsePlayer(
                new JSONObject("{\"playabilityStatus\":"
                        + "{\"status\":\"LOGIN_REQUIRED\"}}"), false) == null);

        String qJson = "{\"playabilityStatus\":{\"status\":\"OK\"},"
                + "\"streamingData\":{\"expiresInSeconds\":\"21540\","
                + "\"formats\":[{\"itag\":18,\"height\":360,\"fps\":30,"
                + "\"mimeType\":\"video/mp4; codecs=avc1\",\"url\":\"https://v/360\"}],"
                + "\"adaptiveFormats\":[{\"height\":1080,\"fps\":30,"
                + "\"mimeType\":\"video/mp4; codecs=avc1\",\"url\":\"https://v/1080\"},"
                + "{\"height\":144,\"fps\":30,\"mimeType\":\"video/mp4\","
                + "\"url\":\"https://v/144\"},{\"mimeType\":\"audio/mp4\","
                + "\"bitrate\":128000,\"url\":\"https://v/a\"}]}}";
        java.util.List<Innertube.Quality> qs = Innertube.parseQualities(
                new JSONObject(qJson));
        eq("qualities count", qs.size(), 3);
        eq("qualities top", qs.get(0).label, "1080p");
        eq("qualities adaptive audio", qs.get(0).audioUrl, "https://v/a");
        eq("qualities progressive no audio", qs.get(1).audioUrl, "");
        eq("qualities lowest", qs.get(2).label, "144p");

        String hlsJson = "{\"playabilityStatus\":{\"status\":\"OK\"},"
                + "\"streamingData\":{\"hlsManifestUrl\":\"https://v/x.m3u8\","
                + "\"formats\":[{\"height\":360,\"url\":\"https://v/18\"}]}}";
        Innertube.Stream hs = Innertube.parsePlayer(
                new JSONObject(hlsJson), false);
        check("player skips HLS, uses progressive", hs != null && !hs.isHls
                && hs.url.equals("https://v/18"));
        check("player log present", Innertube.lastPlayerLog != null);


        // Channel logo + lockup (related) parsing
        String avJson = "{\"videoRenderer\":{\"videoId\":\"vid12345678\","
                + "\"title\":{\"runs\":[{\"text\":\"T\"}]},"
                + "\"ownerText\":{\"runs\":[{\"text\":\"Play DMF\","
                + "\"navigationEndpoint\":{\"browseEndpoint\":"
                + "{\"browseId\":\"UC1234567890\"}}}]},"
                + "\"channelThumbnailSupportedRenderers\":"
                + "{\"channelThumbnailWithLinkRenderer\":{\"thumbnail\":"
                + "{\"thumbnails\":[{\"url\":\"https://yt3.ggpht.com/x=s68\","
                + "\"width\":68}]},\"navigationEndpoint\":"
                + "{\"browseEndpoint\":{\"browseId\":\"UC1234567890\"}}}}}}";
        java.util.List<Innertube.Item> avItems =
                Innertube.parseItems(new JSONObject(avJson), 10);
        eq("avatar parse", avItems.get(0).avatarUrl,
                "https://yt3.ggpht.com/x=s68");
        eq("channelId parse", avItems.get(0).channelId, "UC1234567890");
        String lockJson = "{\"lockupViewModel\":{"
                + "\"contentId\":\"abc12345678\","
                + "\"contentType\":\"LOCKUP_CONTENT_TYPE_VIDEO\","
                + "\"contentImage\":{\"badges\":[{\"text\":\"36:15\"}]},"
                + "\"metadata\":{\"lockupMetadataViewModel\":{"
                + "\"title\":{\"content\":\"Related Song\"},"
                + "\"image\":{\"decoratedAvatarViewModel\":{"
                + "\"avatar\":{\"avatarViewModel\":{\"image\":"
                + "{\"sources\":[{\"url\":\"https://yt3.ggpht.com/y=s68\"}]}}},"
                + "\"a11yLabel\":\"Go to channel Moner Sur\"}},"
                + "\"metadata\":{\"contentMetadataViewModel\":"
                + "{\"metadataRows\":[{\"metadataParts\":"
                + "[{\"text\":{\"content\":\"Moner Sur\"}}]},"
                + "{\"metadataParts\":[{\"text\":{\"content\":\"663K\"},"
                + "\"accessibilityLabel\":\"663 thousand views\"},"
                + "{\"text\":{\"content\":\"3w ago\"},"
                + "\"accessibilityLabel\":\"3 weeks ago\"}]}]}}}}}}";
        java.util.List<Innertube.Item> lockItems =
                Innertube.parseItems(new JSONObject(lockJson), 10);
        eq("lockup items", lockItems.size(), 1);
        eq("lockup title", lockItems.get(0).title, "Related Song");
        eq("lockup channel", lockItems.get(0).channel, "Moner Sur");
        eq("lockup avatar", lockItems.get(0).avatarUrl,
                "https://yt3.ggpht.com/y=s68");
        eq("lockup views", lockItems.get(0).viewCount, 663000L);
        eq("lockup duration", lockItems.get(0).durationSec, 2175.0);

        // SeekMath: drag seek bar + swipe scrub + preview labels
        eq("seek progress half", SeekMath.progressFor(30000, 60000), 500);
        eq("seek progress clamp", SeekMath.progressFor(999999, 60000), 1000);
        eq("seek position half", SeekMath.positionFor(500, 60000), 30000L);
        eq("seek position clamp", SeekMath.positionFor(2000, 60000), 60000L);
        eq("seek swipe fwd", SeekMath.swipePosition(10000, 500f, 1000, 60000), 40000L);
        eq("seek swipe back clamp", SeekMath.swipePosition(10000, -500f, 1000, 60000), 0L);
        eq("seek fmt", SeekMath.fmtTime(754000), "12:34");
        eq("seek fmt hour", SeekMath.fmtTime(3723000), "1:02:03");
        eq("seek delta", SeekMath.fmtDelta(-65000), "-1:05");
        eq("seek delta pos", SeekMath.fmtDelta(30000), "+0:30");

        // Comments / channel header parse (v1.4 features)
        String cJson = "{\"x\": {\"commentEntityPayload\": {\"properties\": {\"content\": {\"content\": \"Nice song\"}, \"publishedTime\": \"2 days ago\"}, \"author\": {\"displayName\": \"\", \"avatarThumbnailUrl\": \"https://yt3.ggpht.com/a=s88\", \"channelCommand\": {\"innertubeCommand\": {\"browseEndpoint\": {\"canonicalBaseUrl\": \"/@RahimBD\"}}}}, \"toolbar\": {\"likeCountNotliked\": \"1.2K\"}}}}";
        java.util.List<Innertube.Comment> comments =
                Innertube.parseComments(new JSONObject(cJson), 20);
        eq("comment count", comments.size(), 1);
        eq("comment text", comments.get(0).text, "Nice song");
        eq("comment author", comments.get(0).author, "@RahimBD");
        eq("comment likes", comments.get(0).likes, "1.2K");
        String chJson = "{\"header\": {\"pageHeaderViewModel\": {\"title\": {\"dynamicTextViewModel\": {\"text\": {\"content\": \"Play DMF\"}}}, \"image\": {\"decoratedAvatarViewModel\": {\"avatar\": {\"avatarViewModel\": {\"image\": {\"sources\": [{\"url\": \"https://yt3.ggpht.com/logo=s160\"}]}}}}}, \"banner\": {\"imageBannerViewModel\": {\"image\": {\"sources\": [{\"url\": \"https://yt3.ggpht.com/banner\"}]}}}, \"metadata\": {\"contentMetadataViewModel\": {\"metadataRows\": [{\"metadataParts\": [{\"text\": {\"content\": \"@PlayDMF\"}}, {\"text\": {\"content\": \"1.2M subscribers\"}}]}]}}}}}";
        Innertube.ChannelInfo ci =
                Innertube.parseChannelInfo(new JSONObject(chJson));
        eq("channel name", ci.name, "Play DMF");
        eq("channel logo", ci.avatarUrl, "https://yt3.ggpht.com/logo=s160");
        eq("channel banner", ci.bannerUrl, "https://yt3.ggpht.com/banner");

        System.out.println("Tests: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
