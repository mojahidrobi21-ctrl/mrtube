package com.mojahid.mrtube;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fast YouTube path via the Innertube API (the same API the YouTube
 * apps use) — one HTTPS round-trip instead of spawning yt-dlp/Python,
 * which was the real cause of the endless spinner. Search uses the WEB
 * client (videoRenderer); playback tries ANDROID -> IOS -> ANDROID_VR
 * -> TVHTML5 for a direct progressive stream URL. Any failure throws
 * and the caller falls back to the existing yt-dlp path. No sign-in,
 * no ads (direct stream). Blocking: call off UI thread.
 */
public final class Innertube {
    private Innertube() {}

    public static class Item {
        public String videoId = "";
        public String title = "";
        public String channel = "";
        public String channelId = "";
        public String avatarUrl = "";
        public double durationSec = 0;
        public long viewCount = 0;
        public long timestampSec = 0;
    }

    public static class Stream {
        public String url;
        public String audioUrl = ""; // adaptive video: merge this audio
        public boolean isHls = false;
        public int height = 0;
        public String client = "";
        public long expiresAtMs;
    }

    /** Per-client result of the last player attempt (copyable proof). */
    public static volatile String lastPlayerLog = "(এখনো চেষ্টা হয়নি)";

    /** Bengali retry status for the UI (round 2/3 etc.). */
    public interface RetryListener { void onRetry(String msg); }

    /** DNS / connect / timeout failures worth retrying (not login/403). */
    static boolean isNetworkError(String msg) {
        if (msg == null) return false;
        String e = msg.toLowerCase(java.util.Locale.US);
        return e.contains("unable to resolve host")
                || e.contains("unknownhost")
                || e.contains("no address associated")
                || e.contains("connectexception")
                || e.contains("failed to connect")
                || e.contains("connection refused")
                || e.contains("connection reset")
                || e.contains("network is unreachable")
                || e.contains("sockettimeout")
                || e.contains("timed out") || e.contains("timeout")
                || e.contains("eofexception");
    }

    private static volatile String visitorData = "";

    // Hardware codec support (set from WatchActivity onCreate).
    // VP9/AV1 without a hardware decoder = black screen with audio
    // on many phones (Mojahid 2026-12-21 22:04: 360p switch, black
    // video area, everything else visible). Default false = safe:
    // prefer H.264/avc, which every phone decodes in hardware.
    /** Low-network mode: start 144p/240p instead of 360p. */
    static volatile boolean preferLow = false;
    /** v2.3: height the current network can carry at start
     *  (Store.networkTargetHeight). Initial stream picks the
     *  closest height at or below this, never above it when a
     *  lower real format exists. */
    static volatile int initialTargetHeight = 360;

    private static int heightScore(int h) {
        int target = preferLow
                ? Math.min(initialTargetHeight, 240)
                : initialTargetHeight;
        if (h <= 0) return 0;
        if (h <= target) return 5000 - (target - h) * 4;
        return 5000 - (h - target) * 20;
    }
    static volatile boolean hwVp9 = false;
    static volatile boolean hwAv1 = false;
    // H.264 assumed until detection runs (every Android phone has a
    // hardware AVC decoder); detection below sets the real value.
    static volatile boolean hwAvc = true;
    // Max hardware-decoded size per codec (0 = unknown / no limit
    // reported). v2.2: a format is only OFFERED if this phone's
    // hardware decoder supports its codec AND size — Mojahid:
    // "সাপোর্ট যতটুকু থাকবে, ততটুকু format দিতে হবে।"
    static volatile int maxAvcW = 0, maxAvcH = 0;
    static volatile int maxVp9W = 0, maxVp9H = 0;
    static volatile int maxAv1W = 0, maxAv1H = 0;

    static void setCodecSupport(android.content.Context ctx) {
        try {
            boolean avc = false, vp9 = false, av1 = false;
            int aW = 0, aH = 0, vW = 0, vH = 0, oW = 0, oH = 0;
            android.media.MediaCodecList list = new android.media
                    .MediaCodecList(android.media.MediaCodecList
                            .REGULAR_CODECS);
            for (android.media.MediaCodecInfo info
                    : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                boolean hw = android.os.Build.VERSION.SDK_INT < 29
                        || info.isHardwareAccelerated();
                if (!hw) continue;
                for (String t : info.getSupportedTypes()) {
                    int kind = "video/avc".equalsIgnoreCase(t) ? 1
                            : "video/x-vnd.on2.vp9"
                                    .equalsIgnoreCase(t) ? 2
                            : "video/av01".equalsIgnoreCase(t) ? 3 : 0;
                    if (kind == 0) continue;
                    int w = 0, h = 0;
                    try {
                        android.media.MediaCodecInfo.VideoCapabilities
                                vc = info.getCapabilitiesForType(t)
                                        .getVideoCapabilities();
                        if (vc != null) {
                            w = vc.getSupportedWidths().getUpper();
                            h = vc.getSupportedHeights().getUpper();
                        }
                    } catch (Exception ignored) {}
                    if (kind == 1) {
                        avc = true;
                        aW = Math.max(aW, w); aH = Math.max(aH, h);
                    } else if (kind == 2) {
                        vp9 = true;
                        vW = Math.max(vW, w); vH = Math.max(vH, h);
                    } else {
                        av1 = true;
                        oW = Math.max(oW, w); oH = Math.max(oH, h);
                    }
                }
            }
            hwAvc = avc; hwVp9 = vp9; hwAv1 = av1;
            maxAvcW = aW; maxAvcH = aH;
            maxVp9W = vW; maxVp9H = vH;
            maxAv1W = oW; maxAv1H = oH;
        } catch (Exception ignored) {}
    }

    /** v2.2 supported-only rule: true only if this phone has a
     *  hardware decoder for the format's codec (and size, when the
     *  decoder reports limits). Unsupported formats are hidden
     *  entirely — never offered with a warning label. */
    static boolean codecSupported(String mime, int width, int height) {
        String m = mime == null ? "" : mime.toLowerCase(
                java.util.Locale.US);
        boolean ok; int maxW, maxH;
        if (m.contains("av01")) {
            ok = hwAv1; maxW = maxAv1W; maxH = maxAv1H;
        } else if (m.contains("vp9") || m.contains("vp09")
                || m.contains("webm")) {
            ok = hwVp9; maxW = maxVp9W; maxH = maxVp9H;
        } else if (m.contains("avc1") || m.contains("mp4")) {
            ok = hwAvc; maxW = maxAvcW; maxH = maxAvcH;
        } else {
            return false; // unknown video codec: do not offer
        }
        if (!ok) return false;
        if (maxW > 0 && width > maxW) return false;
        if (maxH > 0 && height > maxH) return false;
        return true;
    }

    static boolean codecSupported(String mime) {
        return codecSupported(mime, 0, 0);
    }

    /** Codec score: avc1/H.264 strongly first; VP9/AV1 only with
     *  hardware decoder, otherwise heavily penalised (black screen). */
    static int codecScore(String mime) {
        String m = mime == null ? "" : mime.toLowerCase(
                java.util.Locale.US);
        int score = 0;
        if (m.contains("avc1")) score += 1000;
        if (m.contains("mp4")) score += 200;
        if (m.contains("vp9") || m.contains("vp09")
                || m.contains("webm")) {
            score += hwVp9 ? 100 : -2000;
        }
        if (m.contains("av01")) score += hwAv1 ? 100 : -3000;
        return score;
    }

    // ---------------- clients ----------------
    private static class Client {
        final String name, version, key, ua, id;
        boolean embedded = false;
        Client(String n, String v, String k, String ua, String id) {
            name = n; version = v; key = k; this.ua = ua; this.id = id;
        }
        JSONObject context() throws Exception {
            JSONObject c = new JSONObject();
            c.put("clientName", name);
            c.put("clientVersion", version);
            c.put("hl", "en");
            c.put("gl", "BD");
            c.put("utcOffsetMinutes", 360);
            if (!visitorData.isEmpty()) c.put("visitorData", visitorData);
            if (embedded) c.put("clientScreen", "EMBED");
            switch (name) {
                case "ANDROID":
                    c.put("androidSdkVersion", 35);
                    c.put("osName", "Android");
                    c.put("osVersion", "15");
                    c.put("platform", "MOBILE");
                    break;
                case "IOS":
                    c.put("deviceMake", "Apple");
                    c.put("deviceModel", "iPhone17,1");
                    c.put("osName", "iPhone");
                    c.put("osVersion", "18.3.0.22D63");
                    c.put("platform", "MOBILE");
                    break;
                case "VISIONOS":
                    c.put("deviceMake", "Apple");
                    c.put("deviceModel", "RealityDevice17,1");
                    c.put("osName", "visionOS");
                    c.put("osVersion", "26.5.23O471");
                    break;
                case "ANDROID_VR":
                    c.put("androidSdkVersion", 32);
                    c.put("osName", "Android");
                    c.put("osVersion", "12L");
                    c.put("deviceMake", "Oculus");
                    c.put("deviceModel", "Quest 3");
                    break;
            }
            return new JSONObject().put("client", c);
        }
    }

    private static final Client WEB = new Client("WEB", "2.20241201.00.00",
            "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                    + " (KHTML, like Gecko) Chrome/131.0 Safari/537.36", "1");
    // Dec 2026 reality (yt-dlp PO-token guide + live probes):
    // ANDROID/IOS need PO tokens we cannot mint; ANDROID_VR got gated
    // (403 after ~60s); VISIONOS is the anonymous client that still
    // serves direct URLs + HLS with no token and no JS challenge.
    // Order = most likely to play first; raced in parallel waves.
    private static final Client[] PLAYER_CLIENTS = buildClients();

    private static Client[] buildClients() {
        Client visionos = new Client("VISIONOS", "1.02",
                "AIzaSyB-63vPrdThhKuerbB2N_l7Kwwcxj6yUAc",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3)"
                        + " AppleWebKit/605.1.15 (KHTML, like Gecko)"
                        + " Version/26.0 Safari/605.1.15", "101");
        Client vr = new Client("ANDROID_VR", "1.65.10",
                "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w",
                "com.google.android.apps.youtube.vr.oculus/1.65.10"
                        + " (Linux; U; Android 12L; eureka-user"
                        + " Build/SQ3A.220605.009.A1) gzip", "28");
        Client tvEmbed = new Client("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0",
                "AIzaSyDCU8hByM-4DrUqRM6KdxA_jR4XZu-0fI8",
                "Mozilla/5.0 (PlayStation; PlayStation 4/12.02)"
                        + " AppleWebKit/605.1.15 (KHTML, like Gecko)"
                        + " Version/15.4 Safari/605.1.15", "85");
        tvEmbed.embedded = true;
        Client webEmbed = new Client("WEB_EMBEDDED_PLAYER",
                "1.20241201.00.00",
                "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"
                        + " AppleWebKit/537.36 (KHTML, like Gecko)"
                        + " Chrome/131.0 Safari/537.36", "56");
        webEmbed.embedded = true;
        Client mweb = new Client("MWEB", "2.20241201.00.00",
                "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X)"
                        + " AppleWebKit/605.1.15 (KHTML, like Gecko)"
                        + " Version/18.3 Mobile/15E148 Safari/604.1", "2");
        Client tv = new Client("TVHTML5", "7.20241204.18.00",
                "AIzaSyDCU8hByM-4DrUqRM6KdxA_jR4XZu-0fI8",
                "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5)", "7");
        Client android = new Client("ANDROID", "20.10.38",
                "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w",
                "com.google.android.youtube/20.10.38 (Linux; U;"
                        + " Android 15; en_US) gzip", "3");
        Client ios = new Client("IOS", "20.10.4",
                "AIzaSyB-63vPrdThhKuerbB2N_l7Kwwcxj6yUAc",
                "com.google.ios.youtube/20.10.4 (iPhone17,1; U;"
                        + " CPU iOS 18_3 like Mac OS X; en_US)", "5");
        return new Client[]{visionos, vr, tvEmbed, webEmbed,
                mweb, tv, android, ios};
    }

    private static JSONObject postOnce(String host, Client cl, String path,
                                       JSONObject body, int timeoutMs)
            throws Exception {
        URL url = new URL("https://" + host + "/youtubei/v1/" + path
                + "?key=" + cl.key + "&prettyPrint=false");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("User-Agent", cl.ua);
        conn.setRequestProperty("Origin", "https://www.youtube.com");
        conn.setRequestProperty("X-YouTube-Client-Name", cl.id);
        conn.setRequestProperty("X-YouTube-Client-Version", cl.version);
        if (!visitorData.isEmpty()) {
            conn.setRequestProperty("X-Goog-Visitor-Id", visitorData);
        }
        conn.setDoOutput(true);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                code >= 400 ? conn.getErrorStream() : conn.getInputStream(),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        if (code >= 400) throw new Exception("innertube http " + code);
        JSONObject json = new JSONObject(sb.toString());
        String vd = json.optJSONObject("responseContext") == null ? ""
                : json.optJSONObject("responseContext")
                        .optString("visitorData", "");
        if (!vd.isEmpty()) visitorData = vd;
        return json;
    }

    /**
     * Primary host www.youtube.com; if DNS/connect fails there, try
     * youtubei.googleapis.com with the same path/key/payload (the
     * official apps' API host). Alternate only on network failure,
     * so the working www path is never disturbed.
     */
    private static JSONObject post(Client cl, String path, JSONObject body,
                                   int timeoutMs) throws Exception {
        body.put("context", cl.context());
        try {
            return postOnce("www.youtube.com", cl, path, body, timeoutMs);
        } catch (Exception e) {
            if (!isNetworkError(String.valueOf(e))) throw e;
            return postOnce("youtubei.googleapis.com", cl, path, body,
                    timeoutMs);
        }
    }

    /** Retry network/DNS failures: 3 rounds, 1s then 2s backoff. */
    private static JSONObject postRetry(Client cl, String path,
                                        JSONObject body, int timeoutMs,
                                        RetryListener listener)
            throws Exception {
        Exception last = null;
        for (int round = 1; round <= 3; round++) {
            try {
                return post(cl, path, body, timeoutMs);
            } catch (Exception e) {
                last = e;
                if (round == 3 || !isNetworkError(String.valueOf(e)))
                    throw e;
                if (listener != null) listener.onRetry(
                        "Internet আবার চেষ্টা হচ্ছে… (" + (round + 1) + "/৩)");
                Thread.sleep(round * 1000L);
            }
        }
        throw last;
    }

    // ---------------- search suggestions ----------------
    /** YouTube search suggestions, like the original app. */
    public static List<String> suggest(String query) throws Exception {
        String u = "https://suggestqueries.google.com/complete/search"
                + "?client=firefox&ds=yt&q="
                + URLEncoder.encode(query, "UTF-8");
        HttpURLConnection conn =
                (HttpURLConnection) new URL(u).openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        return parseSuggest(sb.toString());
    }

    static List<String> parseSuggest(String json) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(json);
            JSONArray list = arr.optJSONArray(1);
            if (list != null) {
                for (int i = 0; i < list.length() && out.size() < 10; i++) {
                    String s = list.optString(i, "").trim();
                    if (!s.isEmpty()) out.add(s);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ---------------- search / feed / related ----------------
    public static List<Item> search(String query, int limit) throws Exception {
        return search(query, limit, "");
    }

    /** Search with YouTube filter params (today / most viewed). */
    public static List<Item> search(String query, int limit, String params)
            throws Exception {
        return search(query, limit, params, null);
    }

    public static List<Item> search(String query, int limit, String params,
                                    RetryListener listener)
            throws Exception {
        JSONObject body = new JSONObject().put("query", query);
        if (params != null && !params.isEmpty()) body.put("params", params);
        JSONObject json = postRetry(WEB, "search", body, 5000, listener);
        List<Item> items = parseItems(json, limit);
        if (items.isEmpty()) throw new Exception("innertube search empty");
        return items;
    }

    public static List<Item> related(String videoId, int limit)
            throws Exception {
        JSONObject body = new JSONObject().put("videoId", videoId);
        JSONObject json = postRetry(WEB, "next", body, 5000, null);
        List<Item> items = parseItems(json, limit + 1);
        items.removeIf(i -> i.videoId.equals(videoId));
        if (items.isEmpty()) throw new Exception("innertube next empty");
        return items.size() > limit ? items.subList(0, limit) : items;
    }

    static List<Item> parseItems(JSONObject json, int limit) {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        collect(json, out, seen, limit);
        return out;
    }

    private static void collect(Object node, List<Item> out,
                                Set<String> seen, int limit) {
        if (out.size() >= limit || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject lockup = o.optJSONObject("lockupViewModel");
            if (lockup != null) {
                Item it = parseLockup(lockup);
                if (it != null && seen.add(it.videoId)) {
                    out.add(it);
                    if (out.size() >= limit) return;
                }
            }
            for (String key : new String[]{"videoRenderer",
                    "compactVideoRenderer", "videoWithContextRenderer"}) {
                JSONObject r = o.optJSONObject(key);
                if (r != null) {
                    Item it = parseRenderer(r);
                    if (it != null && seen.add(it.videoId)) {
                        out.add(it);
                        if (out.size() >= limit) return;
                    }
                }
            }
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    collect(o.opt(names.optString(i)), out, seen, limit);
                    if (out.size() >= limit) return;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                collect(a.opt(i), out, seen, limit);
                if (out.size() >= limit) return;
            }
        }
    }

    static Item parseRenderer(JSONObject r) {
        String id = r.optString("videoId", "");
        if (id.isEmpty()) return null;
        Item it = new Item();
        it.videoId = id;
        it.title = textOf(r.optJSONObject("title"));
        if (it.title.isEmpty()) it.title = "Video";
        it.channel = firstText(r, "longBylineText", "shortBylineText",
                "ownerText");
        it.durationSec = parseDuration(textOf(r.optJSONObject("lengthText")));
        String views = textOf(r.optJSONObject("viewCountText"));
        if (views.isEmpty()) {
            views = textOf(r.optJSONObject("shortViewCountText"));
        }
        it.viewCount = parseViews(views);
        it.timestampSec = parseAge(
                textOf(r.optJSONObject("publishedTimeText")),
                System.currentTimeMillis() / 1000);
        it.avatarUrl = avatarOf(r);
        it.channelId = channelIdOf(r);
        return it;
    }

    /** Real channel logo URL from a renderer (yt3.ggpht.com), or "". */
    static String avatarOf(JSONObject r) {
        // channelThumbnailSupportedRenderers...thumbnail.thumbnails[]
        try {
            JSONObject ctr = r.optJSONObject(
                    "channelThumbnailSupportedRenderers");
            if (ctr != null) {
                JSONObject link = ctr.optJSONObject(
                        "channelThumbnailWithLinkRenderer");
                if (link != null) {
                    String u = thumbUrl(link.optJSONObject("thumbnail"));
                    if (!u.isEmpty()) return u;
                }
            }
            // avatar.decoratedAvatarViewModel.avatar.avatarViewModel
            //   .image.sources[]
            JSONObject av = r.optJSONObject("avatar");
            if (av != null) {
                JSONObject dec = av.optJSONObject("decoratedAvatarViewModel");
                JSONObject inner = dec == null ? null
                        : dec.optJSONObject("avatar");
                JSONObject vm = inner == null ? null
                        : inner.optJSONObject("avatarViewModel");
                JSONObject img = vm == null ? null
                        : vm.optJSONObject("image");
                String u = sourceUrl(img);
                if (!u.isEmpty()) return u;
            }
            // videoOwnerRenderer style: thumbnail.thumbnails[]
            return thumbUrl(r.optJSONObject("thumbnail"));
        } catch (Exception e) {
            return "";
        }
    }

    private static String thumbUrl(JSONObject thumb) {
        if (thumb == null) return "";
        JSONArray arr = thumb.optJSONArray("thumbnails");
        if (arr == null || arr.length() == 0) return "";
        // Smallest >=68px is plenty for a round logo (fast on slow net).
        String best = "";
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.optJSONObject(i);
            if (t == null) continue;
            String u = t.optString("url", "");
            if (u.isEmpty()) continue;
            if (best.isEmpty()) best = u;
            if (t.optInt("width", 0) >= 68) return u;
        }
        return best;
    }

    private static String sourceUrl(JSONObject img) {
        if (img == null) return "";
        JSONArray arr = img.optJSONArray("sources");
        if (arr == null || arr.length() == 0) return "";
        JSONObject t = arr.optJSONObject(0);
        return t == null ? "" : t.optString("url", "");
    }

    /** Channel browseId from byline/avatar navigation endpoints. */
    static String channelIdOf(JSONObject r) {
        for (String k : new String[]{"ownerText", "longBylineText",
                "shortBylineText"}) {
            JSONObject o = r.optJSONObject(k);
            JSONArray runs = o == null ? null : o.optJSONArray("runs");
            if (runs != null) {
                for (int i = 0; i < runs.length(); i++) {
                    JSONObject run = runs.optJSONObject(i);
                    JSONObject nav = run == null ? null
                            : run.optJSONObject("navigationEndpoint");
                    JSONObject browse = nav == null ? null
                            : nav.optJSONObject("browseEndpoint");
                    if (browse != null) {
                        String id = browse.optString("browseId", "");
                        if (id.startsWith("UC")) return id;
                    }
                }
            }
        }
        try {
            JSONObject ctr = r.optJSONObject(
                    "channelThumbnailSupportedRenderers");
            JSONObject link = ctr == null ? null : ctr.optJSONObject(
                    "channelThumbnailWithLinkRenderer");
            JSONObject nav = link == null ? null
                    : link.optJSONObject("navigationEndpoint");
            JSONObject browse = nav == null ? null
                    : nav.optJSONObject("browseEndpoint");
            if (browse != null) return browse.optString("browseId", "");
        } catch (Exception ignored) {}
        return "";
    }

    /** Related/next items now arrive as lockupViewModel. */
    static Item parseLockup(JSONObject l) {
        if (!"LOCKUP_CONTENT_TYPE_VIDEO".equals(
                l.optString("contentType", ""))) return null;
        String id = l.optString("contentId", "");
        if (id.isEmpty()) return null;
        Item it = new Item();
        it.videoId = id;
        JSONObject meta = l.optJSONObject("metadata");
        JSONObject lm = meta == null ? null
                : meta.optJSONObject("lockupMetadataViewModel");
        if (lm == null) return null;
        JSONObject title = lm.optJSONObject("title");
        it.title = title == null ? "Video"
                : title.optString("content", "Video");
        // Channel logo: lm.image.decoratedAvatarViewModel...
        JSONObject img = lm.optJSONObject("image");
        if (img != null) {
            JSONObject wrap = new JSONObject();
            try { wrap.put("avatar", img); } catch (Exception ignored) {}
            it.avatarUrl = avatarOf(wrap);
            JSONObject dec = img.optJSONObject("decoratedAvatarViewModel");
            JSONObject ctx = dec == null ? null
                    : dec.optJSONObject("rendererContext");
            JSONObject cmd = ctx == null ? null
                    : ctx.optJSONObject("commandContext");
            JSONObject tap = cmd == null ? null
                    : cmd.optJSONObject("onTap");
            JSONObject cmd2 = tap == null ? null
                    : tap.optJSONObject("innertubeCommand");
            JSONObject browse = cmd2 == null ? null
                    : cmd2.optJSONObject("browseEndpoint");
            if (browse != null) {
                it.channelId = browse.optString("browseId", "");
            }
            if (dec != null) {
                String label = dec.optString("a11yLabel", "");
                if (label.startsWith("Go to channel ")) {
                    it.channel = label.substring(14).trim();
                }
            }
        }
        // Metadata rows: [channel] [views, age]
        JSONObject md = lm.optJSONObject("metadata");
        JSONObject cm = md == null ? null
                : md.optJSONObject("contentMetadataViewModel");
        JSONArray rows = cm == null ? null
                : cm.optJSONArray("metadataRows");
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                JSONArray parts = row == null ? null
                        : row.optJSONArray("metadataParts");
                if (parts == null) continue;
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject part = parts.optJSONObject(j);
                    JSONObject text = part == null ? null
                            : part.optJSONObject("text");
                    String c = text == null ? ""
                            : text.optString("content", "").trim();
                    String acc = part == null ? ""
                            : part.optString("accessibilityLabel", "");
                    if (acc.contains("views")) {
                        it.viewCount = parseViews(acc);
                    } else if (acc.contains("ago")) {
                        it.timestampSec = parseAge(acc,
                                System.currentTimeMillis() / 1000);
                    } else if (i == 0 && j == 0 && it.channel.isEmpty()) {
                        it.channel = c;
                    }
                }
            }
        }
        // Duration badge text like 36:15 in thumbnail overlays.
        String json = l.toString();
        Matcher m = Pattern.compile(
                "\"text\":\"(\\d+:\\d{2}(?::\\d{2})?)\"")
                .matcher(json);
        if (m.find()) it.durationSec = parseDuration(m.group(1));
        return it;
    }

    // ---------------- shorts / channel / description / comments ----
    public static class Comment {
        public String author = "";
        public String avatarUrl = "";
        public String text = "";
        public String time = "";
        public String likes = "";
    }

    public static class Details {
        public String description = "";
        public List<Comment> comments = new ArrayList<>();
    }

    public static class ChannelInfo {
        public String name = "";
        public String avatarUrl = "";
        public String bannerUrl = "";
        public String meta = ""; // subscribers / videos line if present
    }

    /** Shorts: short-duration search, filtered to <= 61s when known. */
    public static List<Item> shorts(int limit) throws Exception {
        List<Item> out = new ArrayList<>();
        try {
            out = search("বাংলা shorts ভিডিও", limit * 2, "EgIYAQ==");
        } catch (Exception ignored) {}
        List<Item> shortOnes = new ArrayList<>();
        for (Item i : out) {
            if (i.durationSec <= 0 || i.durationSec <= 61) shortOnes.add(i);
        }
        if (shortOnes.size() < 5) {
            for (Item i : search("#shorts বাংলা", limit)) {
                if (i.durationSec <= 0 || i.durationSec <= 61) {
                    shortOnes.add(i);
                }
            }
        }
        if (shortOnes.isEmpty()) throw new Exception("shorts empty");
        return shortOnes.size() > limit
                ? shortOnes.subList(0, limit) : shortOnes;
    }

    public static ChannelInfo channelInfo(String channelId)
            throws Exception {
        JSONObject json = post(WEB, "browse",
                new JSONObject().put("browseId", channelId), 6000);
        return parseChannelInfo(json);
    }

    static ChannelInfo parseChannelInfo(JSONObject json) {
        ChannelInfo ci = new ChannelInfo();
        JSONObject header = findKey(json, "pageHeaderViewModel");
        if (header != null) {
            JSONObject title = findKey(header, "title");
            if (title != null) ci.name = firstContent(title);
            JSONObject image = header.optJSONObject("image");
            if (image != null) ci.avatarUrl = deepSourceUrl(image);
            JSONObject banner = header.optJSONObject("banner");
            if (banner != null) ci.bannerUrl = deepSourceUrl(banner);
            JSONObject meta = findKey(header, "metadata");
            if (meta != null) ci.meta = joinContents(meta);
        }
        if (ci.avatarUrl.isEmpty()) {
            JSONObject avatar = findKey(json, "avatar");
            if (avatar != null) ci.avatarUrl = deepSourceUrl(avatar);
        }
        return ci;
    }

    /** Description + read-only comments (one /next + continuation). */
    public static Details details(String videoId) throws Exception {
        JSONObject json = post(WEB, "next",
                new JSONObject().put("videoId", videoId), 6000);
        Details d = new Details();
        JSONObject desc = findKey(json, "attributedDescription");
        if (desc != null) d.description = desc.optString("content", "");
        String token = commentsToken(json);
        if (!token.isEmpty()) {
            try {
                JSONObject c = post(WEB, "next",
                        new JSONObject().put("continuation", token), 6000);
                d.comments = parseComments(c, 20);
            } catch (Exception ignored) {}
        }
        return d;
    }

    /** Comments continuation lives in results contents itemSection. */
    static String commentsToken(JSONObject json) {
        try {
            JSONArray contents = json.getJSONObject("contents")
                    .getJSONObject("twoColumnWatchNextResults")
                    .getJSONObject("results").getJSONObject("results")
                    .getJSONArray("contents");
            for (int i = 0; i < contents.length(); i++) {
                JSONObject sec = contents.optJSONObject(i);
                if (sec == null) continue;
                JSONObject item = sec.optJSONObject("itemSectionRenderer");
                if (item == null) continue;
                JSONArray inner = item.optJSONArray("contents");
                if (inner == null) continue;
                for (int k = 0; k < inner.length(); k++) {
                    JSONObject cont = inner.optJSONObject(k) == null ? null
                            : inner.optJSONObject(k)
                                    .optJSONObject("continuationItemRenderer");
                    if (cont == null) continue;
                    String token = cont.getJSONObject("continuationEndpoint")
                            .getJSONObject("continuationCommand")
                            .optString("token", "");
                    if (!token.isEmpty()) return token;
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    static List<Comment> parseComments(JSONObject json, int limit) {
        List<Comment> out = new ArrayList<>();
        collectComments(json, out, limit);
        return out;
    }

    private static void collectComments(Object node, List<Comment> out,
                                        int limit) {
        if (out.size() >= limit || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject p = o.optJSONObject("commentEntityPayload");
            if (p != null) {
                Comment c = new Comment();
                JSONObject props = p.optJSONObject("properties");
                if (props != null) {
                    JSONObject content = props.optJSONObject("content");
                    if (content != null) {
                        c.text = content.optString("content", "");
                    }
                    c.time = props.optString("publishedTime", "");
                }
                JSONObject author = p.optJSONObject("author");
                if (author != null) {
                    c.avatarUrl = author.optString("avatarThumbnailUrl", "");
                    c.author = author.optString("displayName", "");
                    if (c.author.isEmpty()) {
                        String base = findString(author, "canonicalBaseUrl");
                        if (base != null) {
                            c.author = base.replace("/", "");
                        }
                    }
                }
                JSONObject toolbar = p.optJSONObject("toolbar");
                if (toolbar != null) {
                    c.likes = toolbar.optString("likeCountNotliked", "");
                }
                if (!c.text.isEmpty()) out.add(c);
                return;
            }
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    collectComments(o.opt(names.optString(i)), out, limit);
                    if (out.size() >= limit) return;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                collectComments(a.opt(i), out, limit);
                if (out.size() >= limit) return;
            }
        }
    }

    private static JSONObject findKey(Object node, String key) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject hit = o.optJSONObject(key);
            if (hit != null) return hit;
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    JSONObject r = findKey(o.opt(names.optString(i)), key);
                    if (r != null) return r;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = findKey(a.opt(i), key);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static String findString(Object node, String key) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            String hit = o.optString(key, "");
            if (!hit.isEmpty()) return hit;
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String r = findString(o.opt(names.optString(i)), key);
                    if (r != null) return r;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String r = findString(a.opt(i), key);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static String deepSourceUrl(Object node) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONArray arr = o.optJSONArray("sources");
            if (arr != null && arr.length() > 0) {
                JSONObject t = arr.optJSONObject(arr.length() - 1);
                if (t != null && !t.optString("url", "").isEmpty()) {
                    return t.optString("url", "");
                }
            }
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String r = deepSourceUrl(o.opt(names.optString(i)));
                    if (!r.isEmpty()) return r;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String r = deepSourceUrl(a.opt(i));
                if (!r.isEmpty()) return r;
            }
        }
        return "";
    }

    private static String firstContent(JSONObject o) {
        String c = o.optString("content", "");
        if (!c.isEmpty()) return c.trim();
        JSONArray names = o.names();
        if (names != null) {
            for (int i = 0; i < names.length(); i++) {
                Object v = o.opt(names.optString(i));
                if (v instanceof JSONObject) {
                    String r = firstContent((JSONObject) v);
                    if (!r.isEmpty()) return r;
                }
            }
        }
        return "";
    }

    private static String joinContents(Object node) {
        List<String> parts = new ArrayList<>();
        collectContents(node, parts);
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(p);
            if (parts.size() > 4) break;
        }
        return sb.toString();
    }

    private static void collectContents(Object node, List<String> parts) {
        if (parts.size() >= 4 || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            String c = o.optString("content", "");
            if (!c.isEmpty() && c.length() < 80) parts.add(c.trim());
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    collectContents(o.opt(names.optString(i)), parts);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                collectContents(a.opt(i), parts);
            }
        }
    }

    /** Latest videos of a channel (Subscriptions tab), no login. */
    public static List<Item> channelVideos(String channelId, int limit)
            throws Exception {
        JSONObject body = new JSONObject()
                .put("browseId", channelId)
                .put("params", "EgZ2aWRlb3PyBgQKAjoA");
        JSONObject json = post(WEB, "browse", body, 6000);
        List<Item> items = parseItems(json, limit);
        if (items.isEmpty()) throw new Exception("channel empty");
        return items;
    }

    private static String firstText(JSONObject r, String... keys) {
        for (String k : keys) {
            String t = textOf(r.optJSONObject(k));
            if (!t.isEmpty()) return t;
        }
        return "";
    }

    static String textOf(JSONObject o) {
        if (o == null) return "";
        String simple = o.optString("simpleText", "");
        if (!simple.isEmpty()) return simple.trim();
        JSONArray runs = o.optJSONArray("runs");
        if (runs != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < runs.length(); i++) {
                JSONObject run = runs.optJSONObject(i);
                if (run != null) sb.append(run.optString("text", ""));
            }
            return sb.toString().trim();
        }
        return "";
    }

    static double parseDuration(String s) {
        if (s == null || s.isEmpty()) return 0;
        String[] parts = s.trim().split(":");
        try {
            double sec = 0;
            for (String p : parts) sec = sec * 60 + Double.parseDouble(p);
            return sec;
        } catch (Exception e) {
            return 0;
        }
    }

    static long parseViews(String s) {
        if (s == null || s.isEmpty()) return 0;
        String t = s.toLowerCase().replace(",", "").trim();
        Matcher m = Pattern.compile(
                "([0-9]+(?:\\.[0-9]+)?)\\s*(thousand|million|billion|[kmb])?")
                .matcher(t);
        if (!m.find()) return 0;
        double n = Double.parseDouble(m.group(1));
        String suf = m.group(2);
        if ("k".equals(suf) || "thousand".equals(suf)) n *= 1_000;
        else if ("m".equals(suf) || "million".equals(suf)) n *= 1_000_000;
        else if ("b".equals(suf) || "billion".equals(suf)) {
            n *= 1_000_000_000;
        }
        return (long) n;
    }

    static long parseAge(String s, long nowSec) {
        if (s == null || s.isEmpty()) return 0;
        Matcher m = Pattern.compile(
                "(\\d+)\\s*(second|minute|hour|day|week|month|year)")
                .matcher(s.toLowerCase());
        if (!m.find()) return 0;
        long n = Long.parseLong(m.group(1));
        long unit;
        switch (m.group(2)) {
            case "second": unit = 1; break;
            case "minute": unit = 60; break;
            case "hour": unit = 3600; break;
            case "day": unit = 86400; break;
            case "week": unit = 604800; break;
            case "month": unit = 2592000; break;
            default: unit = 31536000; break;
        }
        return nowSec - n * unit;
    }

    // ---------------- playback stream ----------------
    public static String videoIdOf(String url) {
        if (url == null) return "";
        Matcher m = Pattern.compile(
                "(?:v=|youtu\\.be/|shorts/|live/|embed/)([A-Za-z0-9_-]{6,})")
                .matcher(url);
        return m.find() ? m.group(1) : "";
    }

// ---------------- playback stream (parallel client race) ----------------
    private static class Attempt {
        Client client; JSONObject json; String log; long ms;
    }

    private static Attempt attempt(Client cl, String videoId) {
        return attempt(cl, videoId, 4000);
    }

    private static Attempt attempt(Client cl, String videoId,
                                   int timeoutMs) {
        Attempt a = new Attempt();
        a.client = cl;
        long t0 = System.currentTimeMillis();
        try {
            JSONObject body = new JSONObject()
                    .put("videoId", videoId)
                    .put("playbackContext", new JSONObject().put(
                            "contentPlaybackContext",
                            new JSONObject().put("html5Preference",
                                    "HTML5_PREF_WANTS")));
            a.json = post(cl, "player", body, timeoutMs);
            JSONObject ps = a.json.optJSONObject("playabilityStatus");
            JSONObject sd = a.json.optJSONObject("streamingData");
            int prog = 0, adapt = 0;
            if (sd != null) {
                JSONArray f = sd.optJSONArray("formats");
                JSONArray ad = sd.optJSONArray("adaptiveFormats");
                if (f != null) for (int i = 0; i < f.length(); i++) {
                    JSONObject o = f.optJSONObject(i);
                    if (o != null && !o.optString("url").isEmpty()) prog++;
                }
                if (ad != null) for (int i = 0; i < ad.length(); i++) {
                    JSONObject o = ad.optJSONObject(i);
                    if (o != null && !o.optString("url").isEmpty()) adapt++;
                }
            }
            a.log = cl.name + ": " + (ps == null ? "?"
                    : ps.optString("status")
                    + (ps.optString("reason").isEmpty() ? ""
                            : " (" + ps.optString("reason") + ")"))
                    + " prog=" + prog + " adapt=" + adapt
                    + " hls=" + (sd != null
                            && !sd.optString("hlsManifestUrl").isEmpty())
                    + " sabr=" + (sd != null
                            && !sd.optString("serverAbrStreamingUrl")
                                    .isEmpty());
        } catch (Exception e) {
            a.log = cl.name + ": ERROR " + e.getMessage();
        }
        a.ms = System.currentTimeMillis() - t0;
        a.log += " " + a.ms + "ms";
        return a;
    }

    /**
     * Race player clients in two parallel waves (4 + 4), 4s timeout
     * each, ~8s worst case — never the old sequential 14s + yt-dlp
     * 25s spinner. First response with a playable stream wins.
     * Every client's result lands in lastPlayerLog for diagnostics.
     */
    private static JSONObject playerJson(String videoId, boolean audioOnly)
            throws Exception {
        return playerJson(videoId, audioOnly, null, true);
    }

    /**
     * DNS/connect failure (Mojahid 2026-12-21 21:44: every client
     * "Unable to resolve host", ALL FAILED in 56ms) must not give up
     * instantly: re-race up to 3 rounds with 1s/2s backoff, telling
     * the UI each round. Login/403-style failures do not retry.
     */
    private static JSONObject playerJson(String videoId, boolean audioOnly,
                                         RetryListener listener,
                                         boolean allowRetry)
            throws Exception {
        Exception last = null;
        for (int round = 1; round <= 3; round++) {
            long t0 = System.currentTimeMillis();
            try {
                return playerRace(videoId, audioOnly);
            } catch (Exception e) {
                last = e;
                long took = System.currentTimeMillis() - t0;
                // v2.7 ROOT CAUSE of the 29s spinner: a slow race
                // (waves timing out on ~118KB/s) was retried 3
                // rounds because the log contained "timeout", so
                // ~8s x 3 + backoff = ~29s before giving up.
                // Retry ONLY a fast failure (DNS/connect instant
                // fail, <2s — the 2026-12-21 case); a race that
                // already burned seconds throws at once.
                if (!allowRetry || round == 3 || took > 2000
                        || !isNetworkError(lastPlayerLog)) throw e;
                if (listener != null) listener.onRetry(
                        "Internet আবার চেষ্টা হচ্ছে… (" + (round + 1) + "/৩)");
                Thread.sleep(round * 500L);
            }
        }
        throw last;
    }

    private static JSONObject playerRace(String videoId, boolean audioOnly)
            throws Exception {
        StringBuilder log = new StringBuilder();
        long t0 = System.currentTimeMillis();
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            // v2.7: STAGGERED race. v2.6 fired 4 player requests
            // at once; on Mojahid's ~118KB/s net they split the
            // bandwidth, all timed out together, wave 2 repeated
            // it, then 3 retry rounds = 29s (screenshot).
            // Now VISIONOS (the client that actually serves
            // direct URLs) goes ALONE first with the full pipe;
            // the next clients join only if it has not answered
            // in 1.5s. Hard cap ~6s total.
            java.util.concurrent.ExecutorCompletionService<Attempt>
                    ecs = new java.util.concurrent
                            .ExecutorCompletionService<>(pool);
            int submitted = 0, finished = 0, next = 0;
            long deadline = t0 + 6000;
            Attempt winner = null;
            while (winner == null) {
                long now = System.currentTimeMillis();
                // Stagger: 1 client at 0s, +3 at 1.5s, rest at 3.5s.
                int want = now - t0 < 1500 ? 1
                        : now - t0 < 3500 ? 4 : PLAYER_CLIENTS.length;
                while (next < Math.min(want, PLAYER_CLIENTS.length)) {
                    final Client cl = PLAYER_CLIENTS[next++];
                    ecs.submit(() -> attempt(cl, videoId, 3500));
                    submitted++;
                }
                if (finished >= submitted
                        && next >= PLAYER_CLIENTS.length) break;
                long wait = Math.min(deadline - now,
                        finished < submitted ? 250 : 1500);
                if (wait <= 0) break;
                try {
                    java.util.concurrent.Future<Attempt> f =
                            ecs.poll(wait, java.util.concurrent
                                    .TimeUnit.MILLISECONDS);
                    if (f == null) continue;
                    finished++;
                    Attempt a = f.get();
                    log.append(a.log).append('\n');
                    if (a.json != null
                            && parsePlayer(a.json, audioOnly) != null) {
                        winner = a;
                    }
                } catch (Exception e) {
                    finished++;
                    log.append("race error: ")
                            .append(e.getClass().getSimpleName())
                            .append('\n');
                }
            }
            if (winner != null) {
                lastPlayerLog = log + "WINNER " + winner.client.name
                        + " total " + (System.currentTimeMillis() - t0)
                        + "ms";
                winner.json.put("_client", winner.client.name);
                return winner.json;
            }
        } finally {
            pool.shutdownNow();
        }
        lastPlayerLog = log + "ALL FAILED total "
                + (System.currentTimeMillis() - t0) + "ms";
        throw new Exception("innertube all clients failed\n" + lastPlayerLog);
    }

    /**
     * Direct stream via Innertube client race. Video mode starts LOW
     * (HLS adaptive if offered, else 360p) like YouTube on slow net;
     * quality menu can raise it. Throws within ~8s if all blocked.
     */
    public static Stream playerStream(String videoId, boolean audioOnly)
            throws Exception {
        return playerStream(videoId, audioOnly, null, true);
    }

    public static Stream playerStream(String videoId, boolean audioOnly,
                                      RetryListener listener,
                                      boolean allowRetry) throws Exception {
        JSONObject json = playerJson(videoId, audioOnly, listener,
                allowRetry);
        Stream s = parsePlayer(json, audioOnly);
        if (s == null) throw new Exception("no playable stream");
        s.client = json.optString("_client", "");
        return s;
    }

    static Stream parsePlayer(JSONObject json, boolean audioOnly) {
        JSONObject ps = json.optJSONObject("playabilityStatus");
        if (ps != null && !"OK".equals(ps.optString("status"))) return null;
        JSONObject sd = json.optJSONObject("streamingData");
        if (sd == null) return null;
        long expiresSec = sd.optLong("expiresInSeconds", 0);
        Stream s = new Stream();
        s.expiresAtMs = expiresSec > 120
                ? System.currentTimeMillis() + (expiresSec - 120) * 1000
                : System.currentTimeMillis() + 25 * 60 * 1000;
        // Best audio (audio-only mode + adaptive merge partner).
        String bestAudio = null;
        int bestAudioScore = -1;
        JSONArray ad = sd.optJSONArray("adaptiveFormats");
        if (ad != null) {
            for (int i = 0; i < ad.length(); i++) {
                JSONObject f = ad.optJSONObject(i);
                if (f == null) continue;
                String mime = f.optString("mimeType", "");
                String url = f.optString("url", "");
                if (!mime.startsWith("audio/") || url.isEmpty()) continue;
                int score = (mime.contains("mp4") ? 1000000 : 0)
                        - Math.abs(f.optInt("bitrate", 0) - 128000) / 1000;
                if (score > bestAudioScore) {
                    bestAudioScore = score; bestAudio = url;
                }
            }
        }
        if (audioOnly) {
            if (bestAudio == null) return null;
            s.url = bestAudio;
            return s;
        }
        // NOTE: hlsManifestUrl is logged but not used: the ExoPlayer
        // HLS module is not bundled (offline build), so an HLS URL
        // would not play. Progressive/adaptive low-first instead.
        // 1) Progressive, LOW first (360p itag18) for slow net.
        String best = null;
        int bestScore = -1, bestH = 0;
        JSONArray fm = sd.optJSONArray("formats");
        if (fm != null) {
            for (int i = 0; i < fm.length(); i++) {
                JSONObject f = fm.optJSONObject(i);
                if (f == null) continue;
                String url = f.optString("url", "");
                if (url.isEmpty()) continue;
                int h = f.optInt("height", 0);
                // v2.2: Auto/initial stream never picks a codec
                // this phone cannot hardware-decode.
                if (!codecSupported(f.optString("mimeType", ""),
                        f.optInt("width", 0), h)) continue;
                int score = heightScore(h)
                        + codecScore(f.optString("mimeType", ""));
                if (score > bestScore) {
                    bestScore = score; best = url; bestH = h;
                }
            }
        }
        String progBest = best;
        int progH = bestH;
        int target = preferLow
                ? Math.min(initialTargetHeight, 240)
                : initialTargetHeight;
        // 2) Adaptive video + merged audio, up to the network
        // target. An adaptive height at/below target beats a
        // progressive height above target (start must match the
        // network or be lower, Mojahid v2.3).
        best = null; bestScore = -1; bestH = 0;
        if (ad != null && bestAudio != null) {
            for (int i = 0; i < ad.length(); i++) {
                JSONObject f = ad.optJSONObject(i);
                if (f == null) continue;
                String mime = f.optString("mimeType", "");
                String url = f.optString("url", "");
                int h = f.optInt("height", 0);
                if (url.isEmpty() || !mime.startsWith("video/")
                        || h <= 0 || h > Math.max(480, target)) continue;
                if (!codecSupported(mime, f.optInt("width", 0), h)) {
                    continue;
                }
                int score = heightScore(h) + codecScore(mime);
                if (score > bestScore) {
                    bestScore = score; best = url; bestH = h;
                }
            }
            // v2.7: a progressive <=360p SINGLE stream starts
            // faster than adaptive 144/240 (no second audio
            // stream to buffer/merge) whenever the net target
            // is 240p+ (~118KB/s carries 360p easily). Only a
            // 144p-target / data-saver net prefers adaptive low.
            boolean progStartsFaster = progBest != null
                    && progH > 0 && progH <= 360
                    && target >= 240 && !preferLow;
            if (best != null && !progStartsFaster
                    && (progBest == null
                    || (bestH <= target && progH > target)
                    || (preferLow && bestH <= 240))) {
                s.url = best;
                s.audioUrl = bestAudio;
                s.height = bestH;
                return s;
            }
        }
        if (progBest != null) {
            s.url = progBest;
            s.height = progH;
            return s;
        }
        if (best != null) {
            s.url = best;
            s.audioUrl = bestAudio;
            s.height = bestH;
            return s;
        }
        return null;
    }

    // ---------------- quality list (same resolutions as YouTube) ----------------
    public static class Quality {
        public int height;
        public int width = 0;
        public int fps;
        public String label = "";
        public String videoUrl = "";
        public String audioUrl = ""; // empty = progressive (audio inside)
        public long expiresAtMs;
        // v2.0 download sheet
        public long sizeBytes = 0;      // video (+audio) approx
        public String mime = "";
        public boolean muxable = true;  // avc mp4 (+aac) via MediaMuxer
        public boolean progressive = false;
    }

    public static class AudioFmt {
        public String label = "";   // M4A
        public String url = "";
        public long sizeBytes = 0;
        public int bitrate = 0;
        public long expiresAtMs;
    }

    public static class DlFormats {
        public java.util.List<Quality> videos = new ArrayList<>();
        public java.util.List<AudioFmt> audios = new ArrayList<>();
        public long expiresAtMs;
    }

    private static final java.util.Map<String, DlFormats> dlCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Cached download formats if still fresh (instant popup). */
    public static DlFormats cachedDlFormats(String videoId) {
        DlFormats f = dlCache.get(videoId);
        return (f != null && f.expiresAtMs > System.currentTimeMillis())
                ? f : null;
    }

    /** All real download formats 144p..4K + audio, with sizes.
     *  Cached, so the format popup opens instantly on watch page. */
    public static DlFormats downloadFormats(String videoId,
                                            RetryListener listener)
            throws Exception {
        DlFormats cached = cachedDlFormats(videoId);
        if (cached != null) return cached;
        JSONObject json = playerJson(videoId, false, listener, true);
        DlFormats f = parseDlFormats(json);
        if (f.videos.isEmpty() && f.audios.isEmpty()) {
            throw new Exception("no formats");
        }
        dlCache.put(videoId, f);
        return f;
    }

    static long parseSize(JSONObject f, long durationSec) {
        try {
            long cl = Long.parseLong(f.optString("contentLength", "0"));
            if (cl > 0) return cl;
        } catch (Exception ignored) {}
        long br = f.optLong("bitrate", 0);
        return (br > 0 && durationSec > 0) ? br * durationSec / 8 : 0;
    }

    static DlFormats parseDlFormats(JSONObject json) {
        DlFormats out = new DlFormats();
        JSONObject ps = json.optJSONObject("playabilityStatus");
        if (ps != null && !"OK".equals(ps.optString("status"))) return out;
        JSONObject sd = json.optJSONObject("streamingData");
        if (sd == null) return out;
        long expiresAt = System.currentTimeMillis()
                + Math.max(60, sd.optLong("expiresInSeconds", 1500) - 120)
                        * 1000;
        out.expiresAtMs = expiresAt;
        JSONObject vd = json.optJSONObject("videoDetails");
        long dur = vd == null ? 0 : vd.optLong("lengthSeconds", 0);
        // Best AAC/M4A audio (mux partner + audio download).
        String bestAudio = ""; long bestAudioSize = 0; int bestScore = -1;
        JSONArray ad = sd.optJSONArray("adaptiveFormats");
        if (ad != null) {
            for (int i = 0; i < ad.length(); i++) {
                JSONObject f = ad.optJSONObject(i);
                if (f == null) continue;
                String mime = f.optString("mimeType", "");
                String url = f.optString("url", "");
                if (!mime.startsWith("audio/") || url.isEmpty()) continue;
                boolean m4a = mime.contains("mp4");
                int score = (m4a ? 1000000 : 0)
                        - Math.abs(f.optInt("bitrate", 0) - 128000) / 1000;
                if (m4a && score > bestScore) {
                    bestScore = score; bestAudio = url;
                    bestAudioSize = parseSize(f, dur);
                    AudioFmt a = new AudioFmt();
                    a.label = "M4A"; a.url = url;
                    a.sizeBytes = bestAudioSize;
                    a.bitrate = f.optInt("bitrate", 0);
                    a.expiresAtMs = expiresAt;
                    out.audios.clear(); out.audios.add(a);
                }
            }
        }
        java.util.Map<Integer, Quality> byHeight = new java.util.TreeMap<>();
        java.util.Map<Integer, Integer> scores = new java.util.HashMap<>();
        collectDl(sd.optJSONArray("formats"), true, bestAudio,
                bestAudioSize, dur, expiresAt, byHeight, scores);
        collectDl(ad, false, bestAudio, bestAudioSize, dur, expiresAt,
                byHeight, scores);
        out.videos.addAll(byHeight.values());
        out.videos.sort((a, b) -> b.height - a.height);
        return out;
    }

    private static void collectDl(JSONArray arr, boolean progressive,
            String bestAudio, long bestAudioSize, long dur, long expiresAt,
            java.util.Map<Integer, Quality> map,
            java.util.Map<Integer, Integer> scores) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            String mime = f.optString("mimeType", "");
            String url = f.optString("url", "");
            int h = f.optInt("height", 0);
            if (url.isEmpty() || h <= 0 || !mime.startsWith("video/")) {
                continue;
            }
            if (!progressive && bestAudio.isEmpty()) continue;
            String m = mime.toLowerCase(java.util.Locale.US);
            // MediaMuxer (no ffmpeg in MRTube) can join avc1/mp4 video
            // + aac/m4a audio. VP9/AV1 (1440p/4K usually) cannot be
            // muxed to a Gallery MP4 here -> Downloader handoff.
            // v2.2: in-app only if muxable here AND this phone
            // hardware-decodes the codec/size. Otherwise it is a
            // Downloader-handoff row (shown only if that app is
            // installed — see Dl sheet), never a fake in-app row.
            boolean muxable = (progressive
                    || (m.contains("avc1") && m.contains("mp4")))
                    && codecSupported(mime, f.optInt("width", 0), h);
            int score = (muxable ? 5000 : 0) + codecScore(mime)
                    + (progressive ? 25 : 0)
                    + Math.min(20, f.optInt("fps", 30) / 3);
            Integer old = scores.get(h);
            if (old != null && old >= score) continue;
            Quality q = new Quality();
            q.height = h;
            q.width = f.optInt("width", 0);
            q.fps = f.optInt("fps", 30);
            q.label = h + "p" + (q.fps > 30 ? q.fps : "")
                    + (h >= 2160 ? " 4K" : h >= 1440 ? " 2K" : "");
            q.videoUrl = url;
            q.audioUrl = progressive ? "" : bestAudio;
            q.expiresAtMs = expiresAt;
            q.mime = mime;
            q.muxable = muxable;
            q.progressive = progressive;
            q.sizeBytes = parseSize(f, dur)
                    + (progressive ? 0 : bestAudioSize);
            map.put(h, q);
            scores.put(h, score);
        }
    }

    /** All playable resolutions for this video, highest first. */
    public static List<Quality> qualities(String videoId) throws Exception {
        JSONObject json = playerJson(videoId, false, null, false);
        try { dlCache.put(videoId, parseDlFormats(json)); }
        catch (Exception ignored) {}
        List<Quality> qs = parseQualities(json);
        if (qs.isEmpty()) throw new Exception("no qualities");
        return qs;
    }

    static List<Quality> parseQualities(JSONObject json) {
        List<Quality> out = new ArrayList<>();
        JSONObject ps = json.optJSONObject("playabilityStatus");
        if (ps != null && !"OK".equals(ps.optString("status"))) return out;
        JSONObject sd = json.optJSONObject("streamingData");
        if (sd == null) return out;
        long expiresAt = System.currentTimeMillis()
                + Math.max(60, sd.optLong("expiresInSeconds", 1500) - 120)
                        * 1000;
        // Best audio for adaptive (video-only) formats.
        String bestAudio = "";
        int bestAudioScore = -1;
        JSONArray ad = sd.optJSONArray("adaptiveFormats");
        if (ad != null) {
            for (int i = 0; i < ad.length(); i++) {
                JSONObject f = ad.optJSONObject(i);
                if (f == null) continue;
                String mime = f.optString("mimeType", "");
                String url = f.optString("url", "");
                if (!mime.startsWith("audio/") || url.isEmpty()) continue;
                int score = (mime.contains("mp4") ? 1000000 : 0)
                        - Math.abs(f.optInt("bitrate", 0) - 128000) / 1000;
                if (score > bestAudioScore) {
                    bestAudioScore = score;
                    bestAudio = url;
                }
            }
        }
        java.util.Map<Integer, Quality> byHeight =
                new java.util.TreeMap<>();
        java.util.Map<Integer, Integer> scoreByHeight =
                new java.util.HashMap<>();
        collectFormats(sd.optJSONArray("formats"), true, bestAudio,
                expiresAt, byHeight, scoreByHeight);
        collectFormats(ad, false, bestAudio, expiresAt, byHeight,
                scoreByHeight);
        out.addAll(byHeight.values());
        out.sort((a, b) -> b.height - a.height);
        return out;
    }

    private static void collectFormats(JSONArray arr, boolean progressive,
                                       String bestAudio, long expiresAt,
                                       java.util.Map<Integer, Quality> map,
                                       java.util.Map<Integer, Integer> scores) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            String mime = f.optString("mimeType", "");
            String url = f.optString("url", "");
            int h = f.optInt("height", 0);
            if (url.isEmpty() || h <= 0 || !mime.startsWith("video/")) {
                continue;
            }
            if (!progressive && bestAudio.isEmpty()) continue;
            // v2.2 supported-only: a height whose codec/size this
            // phone cannot hardware-decode is not offered at all
            // (e.g. VP9/AV1 1440p/4K without decoder, VP9-only
            // 1080p). If another codec at the same height is
            // supported, that one is collected instead.
            if (!codecSupported(mime, f.optInt("width", 0), h)) {
                continue;
            }
            // Prefer H.264/avc strongly (hardware decode everywhere).
            // Progressive over adaptive at the same height/codec.
            int score = codecScore(mime)
                    + (progressive ? 25 : 0)
                    + Math.min(20, f.optInt("fps", 30) / 3);
            Integer old = scores.get(h);
            if (old != null && old >= score) continue;
            Quality q = new Quality();
            q.height = h;
            q.width = f.optInt("width", 0);
            q.fps = f.optInt("fps", 30);
            q.label = h + "p" + (q.fps > 30 ? q.fps : "");
            q.videoUrl = url;
            q.audioUrl = progressive ? "" : bestAudio;
            q.expiresAtMs = expiresAt;
            q.mime = mime;
            q.progressive = progressive;
            map.put(h, q);
            scores.put(h, score);
        }
    }
}
