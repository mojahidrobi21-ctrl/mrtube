package com.mojahid.mrtube;

import java.util.Locale;

/** Turns yt-dlp / network errors into honest, simple Bengali. Unit-tested. */
public final class Errors {
    private Errors() {}

    public static String friendly(String raw) {
        if (raw == null || raw.trim().isEmpty())
            return "কিছু একটা সমস্যা হয়েছে। আবার চেষ্টা করুন।";
        String e = raw.toLowerCase(Locale.US);

        if (contains(e, "unable to resolve host", "unknownhost",
                "no address associated", "getaddrinfo",
                "name or service not known"))
            return "Internet পাওয়া যাচ্ছে না / DNS সমস্যা — WiFi/SIM check "
                    + "করে আবার চেষ্টা করুন।";
        if (contains(e, "private video", "this video is private", "private account",
                "this account is private"))
            return "এটা private video — মালিক ছাড়া কেউ download করতে পারবে না।";
        if (contains(e, "sign in to confirm", "not a bot", "login required",
                "please log in", "log in to", "login to view", "authentication",
                "cookies", "use --cookies"))
            return "এই platform login ছাড়া video দিচ্ছে না। কিছুক্ষণ পরে আবার চেষ্টা করুন, "
                    + "অথবা অন্য link দিয়ে দেখুন। (App কখনো আপনার password চাইবে না।)";
        if (contains(e, "age-restricted", "age restricted", "confirm your age",
                "inappropriate for some users"))
            return "এটা বয়স-সীমাবদ্ধ (age-restricted) video, login ছাড়া download হবে না।";
        if (contains(e, "drm", "protected content"))
            return "এটা lock করা (DRM) video — download করা যাবে না।";
        if (contains(e, "video unavailable", "this video is unavailable",
                "removed by the uploader", "has been removed", "no longer available",
                "does not exist", "not found", "404"))
            return "Video-টা পাওয়া যাচ্ছে না — হয়তো delete হয়ে গেছে বা link ভুল।";
        if (contains(e, "unsupported url", "no suitable extractor", "unable to extract",
                "is not a valid url"))
            return "এই link-টা app চিনতে পারছে না। Video-র Share button থেকে আবার পাঠিয়ে দেখুন।";
        if (contains(e, "unable to download webpage", "timed out", "timeout",
                "connection", "network", "getaddrinfo", "name or service not known",
                "temporary failure", "eof occurred", "connection reset"))
            return "Internet-এ সমস্যা হচ্ছে। Net ঠিক আছে কিনা দেখে আবার চেষ্টা করুন।";
        if (contains(e, "http error 403", "forbidden"))
            return "Platform download আটকে দিয়েছে (403)। কিছুক্ষণ পরে আবার চেষ্টা করুন।";
        if (contains(e, "http error 429", "too many requests", "rate-limit", "rate limit"))
            return "Platform বলছে একটু বেশি চেষ্টা হয়ে গেছে। কিছুক্ষণ অপেক্ষা করে আবার চেষ্টা করুন।";
        if (contains(e, "no space", "not enough space", "disk full"))
            return "Phone-এ জায়গা শেষ। কিছু file delete করে আবার চেষ্টা করুন।";
        if (contains(e, "requested format is not available", "format is not available"))
            return "এই format-টা এখন পাওয়া যাচ্ছে না। অন্য format বেছে নিন।";
        if (contains(e, "members-only", "members only", "join this channel",
                "premium", "paid content"))
            return "এটা paid / members-only content — free download হবে না।";
        if (contains(e, "live event", "premieres in", "this live"))
            return "এটা live / premiere video — শেষ হওয়ার পরে download করা যাবে।";
        return "Download করা যায়নি। Link-টা ঠিক আছে কিনা দেখে আবার চেষ্টা করুন।";
    }

    private static boolean contains(String haystack, String... needles) {
        for (String n : needles) if (haystack.contains(n)) return true;
        return false;
    }

    /** Short diagnostics text the user can copy/send. No personal data. */
    public static String diagnostics(String platform, String stage, String rawError,
                                     String appVersion, String engineVersion) {
        String err = rawError == null ? "" : rawError.trim();
        if (err.length() > 800) err = err.substring(err.length() - 800);
        return "MRTube diagnostics\n"
                + "App: " + appVersion + "\n"
                + "Engine (yt-dlp): " + engineVersion + "\n"
                + "Platform: " + platform + "\n"
                + "Stage: " + stage + "\n"
                + "Error: " + err;
    }
}
