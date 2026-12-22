package com.mojahid.mrtube;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.Executors;

/**
 * Instant download format sheet (bottom sheet, 3D pop-in).
 * v2.2 supported-only (Mojahid: "সাপোর্ট যতটুকু থাকবে, ততটুকু
 * format"): in-app rows only for formats MRTube can truly
 * download/mux and this phone hardware-decodes; Downloader
 * handoff rows (2K/4K, MP3 convert) only when Mojahid Downloader
 * is actually installed, otherwise hidden entirely.
 */
final class Dl {
    private Dl() {}

    static void showSheet(Activity activity, Yt.Video video,
                          boolean audioTab) {
        // Real hardware codec support before any format is offered.
        Innertube.setCodecSupport(activity);
        final boolean downloaderInstalled = isInstalled(activity,
                "com.mojahid.downloader");
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = Ui.column(activity);
        root.setBackground(Ui.rounded(activity, Color.parseColor("#1c1c1c"),
                24));
        root.setPadding(Ui.dp(activity, 18), Ui.dp(activity, 14),
                Ui.dp(activity, 18), Ui.dp(activity, 18));

        TextView title = Ui.tv(activity, "⬇ Download করুন", 18, Ui.TEXT,
                true);
        root.addView(title);
        TextView sub = Ui.tv(activity, video.title, 13, Ui.MUTED, false);
        sub.setMaxLines(2);
        sub.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 10));
        root.addView(sub);

        LinearLayout tabs = new LinearLayout(activity);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        Button vTab = Ui.btn(activity, "🎬 Video", Ui.CHIP, Ui.TEXT);
        Button aTab = Ui.btn(activity, "🎵 Audio", Ui.CHIP, Ui.TEXT);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.setMargins(0, 0, Ui.dp(activity, 8), 0);
        tabs.addView(vTab, tp);
        tabs.addView(aTab, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(tabs);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout list = Ui.column(activity);
        list.setPadding(0, Ui.dp(activity, 10), 0, 0);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 380)));

        TextView note = Ui.tv(activity,
                "Download শেষ হলে Gallery-তে নিজে নিজে save হবে "
                        + "(Movies/MRTube)।", 12, Ui.MUTED, false);
        note.setPadding(0, Ui.dp(activity, 10), 0, 0);
        root.addView(note);

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setBackgroundDrawable(new android.graphics.drawable
                    .ColorDrawable(Color.TRANSPARENT));
        }
        dialog.show();
        // 3D pop-in
        root.setCameraDistance(8000 * activity.getResources()
                .getDisplayMetrics().density);
        root.setRotationX(18f);
        root.setScaleX(0.94f); root.setScaleY(0.94f);
        root.setAlpha(0f);
        root.animate().rotationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(300).start();

        boolean[] showAudio = {audioTab};
        Innertube.DlFormats[] holder = {Innertube.cachedDlFormats(
                video.videoId)};

        Runnable render = () -> {
            boolean aud = showAudio[0];
            vTab.setBackground(Ui.rounded(activity,
                    aud ? Ui.CHIP : Color.WHITE, 99));
            vTab.setTextColor(aud ? Ui.TEXT : Color.BLACK);
            aTab.setBackground(Ui.rounded(activity,
                    aud ? Color.WHITE : Ui.CHIP, 99));
            aTab.setTextColor(aud ? Color.BLACK : Ui.TEXT);
            list.removeAllViews();
            if (holder[0] == null) {
                TextView loading = Ui.tv(activity,
                        "Format আনা হচ্ছে… একটু অপেক্ষা করুন", 14,
                        Ui.MUTED, false);
                loading.setPadding(0, Ui.dp(activity, 18), 0,
                        Ui.dp(activity, 18));
                list.addView(loading);
                return;
            }
            if (!aud) {
                // v2.2: only supported rows. In-app = muxable +
                // hardware-decodable here; handoff rows only if
                // Downloader is installed. Everything else hidden.
                java.util.List<Innertube.Quality> shown =
                        new java.util.ArrayList<>();
                for (Innertube.Quality q : holder[0].videos) {
                    if (q.muxable && Innertube.codecSupported(
                            q.mime, q.width, q.height)) {
                        shown.add(q);
                    } else if (!q.muxable && downloaderInstalled) {
                        shown.add(q);
                    }
                }
                if (shown.isEmpty()) {
                    TextView none = Ui.tv(activity,
                            "এই phone-এ চলবে এমন video format "
                                    + "পাওয়া যায়নি।", 14,
                            Ui.MUTED, false);
                    none.setPadding(0, Ui.dp(activity, 18), 0,
                            Ui.dp(activity, 18));
                    list.addView(none);
                }
                int best = shown.isEmpty() ? 0 : shown.get(0).height;
                for (Innertube.Quality q : shown) {
                    String badge = q.height == best ? "  ⭐ BEST"
                            : q.height == 720 ? "  🔥 জনপ্রিয়" : "";
                    String size = q.sizeBytes > 0
                            ? " • ~" + DownloadService.humanBytes(
                                    q.sizeBytes) : "";
                    String how = q.muxable
                            ? "MP4 • Gallery-তে save হবে"
                            : "Mojahid Downloader app দিয়ে নামবে "
                                    + "(এই quality MRTube-এ জোড়া যায় না)";
                    list.addView(row(activity,
                            "🎬 " + q.label + badge,
                            how + size, q.muxable, () -> {
                                dialog.dismiss();
                                if (q.muxable) {
                                    DownloadService.start(activity, video,
                                            q.videoUrl, q.audioUrl, false,
                                            q.label, q.sizeBytes);
                                    toast(activity, q.label
                                            + " download শুরু হয়েছে — "
                                            + "notification-এ progress "
                                            + "দেখবেন, শেষ হলে Gallery-তে "
                                            + "পাবেন।");
                                } else {
                                    handoff(activity, video);
                                }
                            }));
                }
            } else {
                for (Innertube.AudioFmt a : holder[0].audios) {
                    String size = a.sizeBytes > 0
                            ? " • ~" + DownloadService.humanBytes(
                                    a.sizeBytes) : "";
                    list.addView(row(activity,
                            "🎵 M4A audio" + (a.bitrate > 0
                                    ? " " + (a.bitrate / 1000) + "kbps" : ""),
                            "সব phone-এ চলে • Music/MRTube-তে save হবে"
                                    + size, true, () -> {
                                dialog.dismiss();
                                DownloadService.start(activity, video,
                                        a.url, "", true, "M4A audio",
                                        a.sizeBytes);
                                toast(activity, "Audio download শুরু "
                                        + "হয়েছে — শেষ হলে Music/MRTube-তে "
                                        + "পাবেন।");
                            }));
                }
                // MP3 convert needs Downloader: hide the row
                // entirely when that app is not installed (v2.2).
                if (downloaderInstalled) list.addView(row(activity,
                        "🎵 MP3 convert",
                        "সত্যিকারের MP3 বানাতে Mojahid Downloader app "
                                + "লাগবে — tap করলেই ওখানে যাবে",
                        false, () -> {
                            dialog.dismiss();
                            handoff(activity, video);
                        }));
            }
        };
        vTab.setOnClickListener(x -> { showAudio[0] = false; render.run(); });
        aTab.setOnClickListener(x -> { showAudio[0] = true; render.run(); });
        render.run();

        if (holder[0] == null) {
            long t0 = System.currentTimeMillis();
            Handler ui = new Handler(Looper.getMainLooper());
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    Innertube.DlFormats f = Innertube.downloadFormats(
                            video.videoId, msg -> ui.post(() -> {
                                if (holder[0] == null && list.getChildCount() > 0
                                        && list.getChildAt(0)
                                                instanceof TextView) {
                                    ((TextView) list.getChildAt(0))
                                            .setText(msg);
                                }
                            }));
                    ui.post(() -> {
                        holder[0] = f;
                        if (dialog.isShowing()) render.run();
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        list.removeAllViews();
                        TextView err = Ui.tv(activity,
                                "Format আনা যায়নি — "
                                        + Errors.friendly(String.valueOf(
                                                e.getMessage()))
                                        + "\nআবার চেষ্টা করুন।",
                                14, Ui.RED, false);
                        list.addView(err);
                    });
                }
            });
        }
    }

    private static View row(Activity activity, String main, String subText,
                            boolean inApp, Runnable onTap) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.rounded(activity, Ui.CHIP, 16));
        row.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 12),
                Ui.dp(activity, 14), Ui.dp(activity, 12));
        LinearLayout texts = Ui.column(activity);
        texts.addView(Ui.tv(activity, main, 16, Ui.TEXT, true));
        TextView s = Ui.tv(activity, subText, 12, Ui.MUTED, false);
        s.setPadding(0, Ui.dp(activity, 2), 0, 0);
        texts.addView(s);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = Ui.tv(activity, inApp ? "⬇" : "↗", 20,
                inApp ? Ui.LIME : Ui.MUTED, true);
        row.addView(arrow);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, Ui.dp(activity, 8));
        row.setLayoutParams(lp);
        row.setClickable(true);
        row.setOnClickListener(x -> {
            row.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90)
                    .withEndAction(() -> {
                        row.setScaleX(1f); row.setScaleY(1f);
                        onTap.run();
                    }).start();
        });
        return row;
    }

    private static boolean isInstalled(Activity activity,
                                       String pkg) {
        try {
            activity.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static void handoff(Activity activity, Yt.Video video) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setComponent(new ComponentName("com.mojahid.downloader",
                    "com.mojahid.downloader.PopupActivity"));
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TEXT, video.url());
            activity.startActivity(intent);
        } catch (Exception e) {
            toast(activity, "Mojahid Downloader app-টা এই phone-এ নেই। "
                    + "ওটা install করলে 4K আর MP3 convert হবে। "
                    + "MRTube-এর ভিতরে 1080p পর্যন্ত আর M4A নামবে।");
        }
    }

    private static void toast(Activity a, String msg) {
        Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
    }
}
