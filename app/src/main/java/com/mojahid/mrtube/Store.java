package com.mojahid.mrtube;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Local data: history, favorites (Library), likes, recent searches,
 * settings. Everything stays on the phone — no account, no login.
 */
public final class Store {
    private Store() {}

    private static SharedPreferences prefs;
    private static Context appContext;

    public static synchronized void init(Context ctx) {
        appContext = ctx.getApplicationContext();
        if (prefs == null) {
            prefs = appContext
                    .getSharedPreferences("mrtube", Context.MODE_PRIVATE);
        }
    }

    // ---- measured network speed (v2.3 initial quality) ----
    /** Real download speed sampled during playback (TrafficStats),
     *  smoothed. Used so a video STARTS at a quality the current
     *  network can carry, or lower — never above it. */
    public static void setMeasuredKbps(int kbps) {
        if (kbps <= 0 || kbps > 200000) return;
        int old = prefs.getInt("measured_kbps", 0);
        int smooth = old > 0 ? (old * 2 + kbps) / 3 : kbps;
        prefs.edit().putInt("measured_kbps", smooth)
                .putLong("measured_kbps_at",
                        System.currentTimeMillis()).apply();
    }

    public static int measuredKbps() {
        long at = prefs.getLong("measured_kbps_at", 0);
        if (at <= 0 || System.currentTimeMillis() - at
                > 30 * 60 * 1000L) return 0;
        return prefs.getInt("measured_kbps", 0);
    }

    /** Height a video should START at for the network right now:
     *  very slow 144/240, medium 360, good 480, measured-fast 720.
     *  Auto steps up later when the buffer is healthy; a manual
     *  quality choice is never overridden by this. */
    public static int networkTargetHeight() {
        // v2.6: at ~42KB/s (Mojahid screenshot) even 240p
        // (~40-60KB/s) cannot start; slow/data-saver = 144p.
        if (dataSaver() || slowNet()) return 144;
        int kbps = measuredKbps();
        boolean measured = kbps > 0;
        if (!measured && appContext != null) {
            try {
                android.net.ConnectivityManager cm =
                        (android.net.ConnectivityManager) appContext
                                .getSystemService(
                                        Context.CONNECTIVITY_SERVICE);
                android.net.Network net = cm.getActiveNetwork();
                android.net.NetworkCapabilities caps = net == null
                        ? null : cm.getNetworkCapabilities(net);
                if (caps != null) {
                    kbps = caps.getLinkDownstreamBandwidthKbps();
                }
            } catch (Exception ignored) {}
        }
        if (kbps <= 0) return 360;
        if (kbps < 650) return 144;
        if (kbps < 1200) return 240;
        if (kbps < 1600) return 360;
        if (kbps < 3200) return 480;
        // Link-rate alone (WiFi) is inflated: unmeasured starts
        // at 480 and Auto steps up; only a real measured speed
        // earns a 720p start.
        return measured ? 720 : 480;
    }

    // ---- settings ----
    public static boolean backgroundAudio() {
        return prefs.getBoolean("background_audio", true);
    }

    public static void setBackgroundAudio(boolean on) {
        prefs.edit().putBoolean("background_audio", on).apply();
    }

    public static boolean floatingVideo() {
        return prefs.getBoolean("floating_video", true);
    }

    public static void setFloatingVideo(boolean on) {
        prefs.edit().putBoolean("floating_video", on).apply();
    }

    public static long engineUpdatedAt() {
        return prefs.getLong("engine_updated_at", 0);
    }

    public static void setEngineUpdatedAt(long t) {
        prefs.edit().putLong("engine_updated_at", t).apply();
    }

    public static boolean dataSaver() {
        return prefs.getBoolean("data_saver", false);
    }
    public static void setDataSaver(boolean on) {
        prefs.edit().putBoolean("data_saver", on).apply();
    }
    /** Learned slow net — EXPIRES after 20 min (v2.1). Before,
     *  this boolean never expired, so one bad evening pinned
     *  every later video to 144p/240p forever. */
    public static boolean slowNet() {
        if (!prefs.getBoolean("slow_net", false)) return false;
        long at = prefs.getLong("slow_net_at", 0);
        return at > 0
                && System.currentTimeMillis() - at < 20 * 60 * 1000L;
    }
    public static void setSlowNet(boolean on) {
        prefs.edit().putBoolean("slow_net", on)
                .putLong("slow_net_at",
                        on ? System.currentTimeMillis() : 0)
                .apply();
    }
    public static boolean autoplayNext() {
        return prefs.getBoolean("autoplay_next", true);
    }
    public static void setAutoplayNext(boolean on) {
        prefs.edit().putBoolean("autoplay_next", on).apply();
    }
    public static boolean nightMode() {
        return prefs.getBoolean("night_eye", false);
    }
    public static void setNightMode(boolean on) {
        prefs.edit().putBoolean("night_eye", on).apply();
    }

    // ---- subscriptions (local follow, no Gmail needed) ----
    public static class Channel {
        public String id = "", name = "", avatarUrl = "";
    }
    public static List<Channel> subscriptions() {
        List<Channel> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(
                    prefs.getString("subscriptions", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Channel c = new Channel();
                c.id = o.optString("id", "");
                c.name = o.optString("name", "");
                c.avatarUrl = o.optString("avatar", "");
                if (!c.name.isEmpty()) out.add(c);
            }
        } catch (Exception ignored) {}
        return out;
    }
    public static boolean isSubscribed(String channelId, String name) {
        for (Channel c : subscriptions()) {
            if (!channelId.isEmpty() && channelId.equals(c.id)) return true;
            if (channelId.isEmpty() && name.equalsIgnoreCase(c.name)) {
                return true;
            }
        }
        return false;
    }
    /** Returns new state: true = now following. */
    public static boolean toggleSubscribe(Yt.Video v) {
        List<Channel> list = subscriptions();
        boolean exists = list.removeIf(c ->
                (!v.channelId.isEmpty() && v.channelId.equals(c.id))
                || (v.channelId.isEmpty()
                        && v.channel.equalsIgnoreCase(c.name)));
        if (!exists) {
            Channel c = new Channel();
            c.id = v.channelId; c.name = v.channel;
            c.avatarUrl = v.avatarUrl;
            list.add(0, c);
        }
        JSONArray arr = new JSONArray();
        for (Channel c : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", c.id); o.put("name", c.name);
                o.put("avatar", c.avatarUrl);
            } catch (Exception ignored) {}
            arr.put(o);
        }
        prefs.edit().putString("subscriptions", arr.toString()).apply();
        return !exists;
    }

    // ---- video lists (history / favorites / watch later) ----
    public static List<Yt.Video> history() { return loadList("history"); }
    public static List<Yt.Video> favorites() { return loadList("favorites"); }
    public static List<Yt.Video> watchLater() { return loadList("watch_later"); }
    public static boolean isWatchLater(String videoId) {
        for (Yt.Video v : watchLater()) {
            if (v.videoId.equals(videoId)) return true;
        }
        return false;
    }
    public static boolean toggleWatchLater(Yt.Video v) {
        List<Yt.Video> list = watchLater();
        boolean exists = list.removeIf(x -> x.videoId.equals(v.videoId));
        if (!exists) list.add(0, v);
        saveList("watch_later", list);
        return !exists;
    }
    public static void removeWatchLater(String videoId) {
        List<Yt.Video> list = watchLater();
        list.removeIf(x -> x.videoId.equals(videoId));
        saveList("watch_later", list);
    }

    public static void addHistory(Yt.Video v) {
        v.watchedAtMs = System.currentTimeMillis();
        List<Yt.Video> list = history();
        list.removeIf(x -> x.videoId.equals(v.videoId));
        list.add(0, v);
        while (list.size() > 60) list.remove(list.size() - 1);
        saveList("history", list);
    }

    public static boolean isFavorite(String videoId) {
        for (Yt.Video v : favorites()) if (v.videoId.equals(videoId)) return true;
        return false;
    }

    /** Returns the new state: true = now in Library. */
    public static boolean toggleFavorite(Yt.Video v) {
        List<Yt.Video> list = favorites();
        boolean exists = list.removeIf(x -> x.videoId.equals(v.videoId));
        if (!exists) list.add(0, v);
        saveList("favorites", list);
        return !exists;
    }

    public static void clearHistory() {
        SharedPreferences.Editor e = prefs.edit().remove("history");
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("resume_")) e.remove(key);
        }
        e.apply();
    }

    private static List<Yt.Video> loadList(String key) {
        String json = prefs.getString(key, null);
        if (json == null) return new ArrayList<>();
        return Yt.videosFromJson(json);
    }

    private static void saveList(String key, List<Yt.Video> list) {
        prefs.edit().putString(key, Yt.videosToJson(list)).apply();
    }

    // ---- likes (local only, like the demo Like button) ----
    public static boolean isLiked(String videoId) {
        return prefs.getBoolean("like_" + videoId, false);
    }

    public static boolean toggleLike(String videoId) {
        boolean now = !isLiked(videoId);
        prefs.edit().putBoolean("like_" + videoId, now).apply();
        return now;
    }

    // ---- recent searches ----
    public static List<String> recentSearches() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("recent_searches", "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i));
        } catch (Exception ignored) {}
        return out;
    }

    public static void addRecentSearch(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return;
        List<String> list = recentSearches();
        list.removeIf(x -> x.equalsIgnoreCase(q));
        list.add(0, q);
        while (list.size() > 10) list.remove(list.size() - 1);
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        prefs.edit().putString("recent_searches", arr.toString()).apply();
    }

    // ---- resume positions ----
    public static long resumeMs(String videoId) {
        return prefs.getLong("resume_" + videoId, 0);
    }

    public static void setResumeMs(String videoId, long ms) {
        setResumeMs(videoId, ms, 0);
    }

    /** commit(), not apply(): position must survive the app being
     *  killed right after pause/back/mini-close. */
    public static void setResumeMs(String videoId, long ms, long durMs) {
        if (videoId == null || videoId.isEmpty()) return;
        SharedPreferences.Editor e = prefs.edit();
        if (ms < 5000) e.remove("resume_" + videoId);
        else e.putLong("resume_" + videoId, ms);
        if (durMs > 0) e.putLong("resume_dur_" + videoId, durMs);
        e.commit();
    }

    public static long resumeDurationMs(String videoId) {
        return prefs.getLong("resume_dur_" + videoId, 0);
    }
}
