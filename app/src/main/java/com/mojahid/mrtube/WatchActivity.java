package com.mojahid.mrtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PictureInPictureParams;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.media3.ui.PlayerView;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Watch page like the approved demo: player on top (tap = play at once,
 * thumbnail + spinner while the stream is fetched), title + channel,
 * Like / Share / Download / Audio only, related videos below.
 * Phone lock / screen off: audio keeps playing (PlaybackService).
 * Floating PiP + touch-lock included.
 */
public class WatchActivity extends Activity {
    private static Yt.Video current;
    private static boolean audioOnlyMode = false;

    private final ExecutorService bg = Executors.newCachedThreadPool();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private PlayerView playerView;
    private FrameLayout playerWrap;
    private ImageView thumbOverlay;
    private ProgressBar spinner;
    private TextView statusText;
    private MediaController controller;
    private ListenableFuture<MediaController> controllerFuture;
    private boolean locked = false;
    private FrameLayout lockOverlay;
    private Button likeBtn;
    private Button favBtn;
    private LinearLayout relatedBox;
    private boolean inPip = false;

    public static void open(Context ctx, Yt.Video video, boolean audioOnly) {
        current = video;
        audioOnlyMode = audioOnly;
        Store.init(ctx);
        Store.addHistory(video);
        ctx.startActivity(new Intent(ctx, WatchActivity.class));
    }

    private int dp(int v) { return Ui.dp(this, v); }
    private TextView tv(String s, float sp, int color, boolean bold) {
        return Ui.tv(this, s, sp, color, bold);
    }
    private void ui(Runnable r) { uiHandler.post(r); }
    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Store.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (current == null) {
            finish();
            return;
        }
        buildUi();
        startPlayback();
        loadRelated();
    }

    private void buildUi() {
        Yt.Video v = current;
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.BG);

        // Player area (16:9)
        playerWrap = new FrameLayout(this);
        playerWrap.setBackgroundColor(Color.BLACK);
        int w = getResources().getDisplayMetrics().widthPixels;
        playerView = new PlayerView(this);
        playerView.setShowNextButton(false);
        playerView.setShowPreviousButton(false);
        playerWrap.addView(playerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
        thumbOverlay = new ImageView(this);
        thumbOverlay.setScaleType(ImageView.ScaleType.CENTER_CROP);
        playerWrap.addView(thumbOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
        Img.load(this, v.thumbnail, thumbOverlay);
        spinner = new ProgressBar(this);
        FrameLayout.LayoutParams spinLp = new FrameLayout.LayoutParams(
                dp(52), dp(52));
        spinLp.gravity = Gravity.CENTER;
        playerWrap.addView(spinner, spinLp);

        // Lock + floating buttons over the player
        LinearLayout topBtns = new LinearLayout(this);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        Button lockBtn = smallBtn("🔒 Lock");
        lockBtn.setOnClickListener(x -> setLocked(true));
        topBtns.addView(lockBtn);
        Button pipBtn = smallBtn("▣ Floating");
        pipBtn.setOnClickListener(x -> enterPip());
        LinearLayout.LayoutParams pipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pipLp.setMargins(dp(8), 0, 0, 0);
        topBtns.addView(pipBtn, pipLp);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP | Gravity.END;
        topLp.setMargins(0, dp(10), dp(10), 0);
        playerWrap.addView(topBtns, topLp);

        // Touch-lock overlay: eats touches except Unlock.
        lockOverlay = new FrameLayout(this);
        lockOverlay.setVisibility(View.GONE);
        lockOverlay.setClickable(true);
        lockOverlay.setOnTouchListener((view, e) -> true);
        TextView lockMsg = tv("🔒 Lock করা আছে — screen-এ হাত লাগলেও ভিডিও থামবে না",
                13, Ui.TEXT, true);
        lockMsg.setGravity(Gravity.CENTER);
        lockMsg.setBackgroundColor(Color.argb(150, 0, 0, 0));
        lockMsg.setPadding(dp(14), dp(10), dp(14), dp(10));
        FrameLayout.LayoutParams msgLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        msgLp.setMargins(dp(16), dp(16), dp(16), 0);
        lockOverlay.addView(lockMsg, msgLp);
        Button unlock = smallBtn("🔓 Unlock");
        unlock.setPadding(dp(22), dp(12), dp(22), dp(12));
        unlock.setOnClickListener(x -> setLocked(false));
        FrameLayout.LayoutParams unlockLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        unlockLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        unlockLp.setMargins(0, 0, 0, dp(28));
        lockOverlay.addView(unlock, unlockLp);
        playerWrap.addView(lockOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));

        root.addView(playerWrap);

        ScrollView scroll = new ScrollView(this);
        LinearLayout page = Ui.column(this);
        page.setPadding(dp(16), dp(14), dp(16), dp(24));

        TextView title = tv(v.title, 17, Ui.TEXT, true);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        page.addView(title);
        String sub = YtFormat.subLine(v.channel, v.viewCount, v.timestampSec,
                System.currentTimeMillis());
        if (!sub.isEmpty()) page.addView(tv(sub, 13, Ui.MUTED, false));

        statusText = tv(audioOnlyMode
                ? "🎵 Audio only — phone lock করলেও শোনা যাবে"
                : "🔒 Phone lock করলেও audio চলবে", 12, Ui.MUTED, false);
        statusText.setPadding(0, dp(6), 0, 0);
        page.addView(statusText);

        // Actions like the demo
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, dp(6));
        likeBtn = actionBtn(likeLabel());
        likeBtn.setOnClickListener(x -> {
            Store.toggleLike(v.videoId);
            likeBtn.setText(likeLabel());
        });
        actions.addView(likeBtn);
        Button share = actionBtn("↗ Share");
        share.setOnClickListener(x -> shareVideo(v));
        actions.addView(share, gapLp());
        Button dl = actionBtn("↓ Download");
        dl.setBackground(Ui.rounded(this, Color.parseColor("#14532d"), 99));
        dl.setTextColor(Color.parseColor("#86efac"));
        dl.setOnClickListener(x -> download(this, v, false));
        actions.addView(dl, gapLp());
        Button audio = actionBtn(audioOnlyMode ? "🎬 Video দেখুন" : "🎵 Audio only");
        audio.setOnClickListener(x -> {
            audioOnlyMode = !audioOnlyMode;
            audio.setText(audioOnlyMode ? "🎬 Video দেখুন" : "🎵 Audio only");
            startPlayback();
        });
        actions.addView(audio, gapLp());
        page.addView(actions);

        LinearLayout actions2 = new LinearLayout(this);
        actions2.setOrientation(LinearLayout.HORIZONTAL);
        favBtn = actionBtn(favLabel());
        favBtn.setOnClickListener(x -> {
            boolean now = Store.toggleFavorite(v);
            favBtn.setText(favLabel());
            toast(now ? "Library-তে রাখা হয়েছে" : "Library থেকে সরানো হয়েছে");
        });
        actions2.addView(favBtn);
        Button dlAudio = actionBtn("↓ MP3/M4A নামান");
        dlAudio.setOnClickListener(x -> download(this, v, true));
        actions2.addView(dlAudio, gapLp());
        page.addView(actions2);

        TextView relHead = tv("আরো ভিডিও", 16, Ui.TEXT, true);
        relHead.setPadding(0, dp(20), 0, dp(4));
        page.addView(relHead);
        relatedBox = Ui.column(this);
        relatedBox.setPadding(-dp(16), 0, -dp(16), 0);
        page.addView(relatedBox);

        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private LinearLayout.LayoutParams gapLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), 0, 0, 0);
        return lp;
    }

    private Button smallBtn(String text) {
        Button b = Ui.btn(this, text, Color.argb(190, 15, 23, 42), Ui.TEXT);
        b.setTextSize(12);
        return b;
    }

    private Button actionBtn(String text) {
        Button b = Ui.btn(this, text, Ui.CHIP, Ui.TEXT);
        b.setTextSize(13);
        return b;
    }

    private String likeLabel() {
        return Store.isLiked(current.videoId) ? "👍 Liked" : "👍 Like";
    }

    private String favLabel() {
        return Store.isFavorite(current.videoId)
                ? "★ Library-তে আছে" : "☆ Library-তে রাখুন";
    }

    private void shareVideo(Yt.Video v) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, v.title + "\n" + v.url());
        startActivity(Intent.createChooser(send, "Share করুন"));
    }

    // ---------------- playback ----------------
    private void startPlayback() {
        Yt.Video v = current;
        spinner.setVisibility(View.VISIBLE);
        thumbOverlay.setVisibility(View.VISIBLE);
        statusText.setText("ভিডিও আনা হচ্ছে…");
        bg.execute(() -> {
            try {
                String stream = audioOnlyMode
                        ? Yt.audioStreamUrl(this, v.url())
                        : Yt.streamUrl(this, v.url());
                ui(() -> playStream(stream));
            } catch (Exception e) {
                String raw = String.valueOf(e.getMessage());
                ui(() -> {
                    spinner.setVisibility(View.GONE);
                    statusText.setText(Errors.friendly(raw));
                    new AlertDialog.Builder(this)
                            .setTitle("ভিডিও চলল না")
                            .setMessage(Errors.friendly(raw))
                            .setPositiveButton("আবার চেষ্টা করুন",
                                    (d, w) -> startPlayback())
                            .setNeutralButton("↓ Download করুন",
                                    (d, w) -> download(this, v, false))
                            .setNegativeButton("বন্ধ করুন", null)
                            .show();
                });
            }
        });
    }

    private void playStream(String stream) {
        Yt.Video v = current;
        PlaybackService.streamUri = stream;
        PlaybackService.title = v.title;
        PlaybackService.artist = v.channel;
        PlaybackService.thumb = v.thumbnail;
        PlaybackService.startPositionMs = Store.resumeMs(v.videoId);
        Intent svc = new Intent(this, PlaybackService.class).setAction("LOAD");
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        connectController();
        statusText.setText(audioOnlyMode
                ? "🎵 Audio only — phone lock করলেও শোনা যাবে"
                : "🔒 Phone lock করলেও audio চলবে");
    }

    private void connectController() {
        if (controller != null) {
            playerView.setPlayer(controller);
            hideOverlayWhenPlaying();
            return;
        }
        SessionToken token = new SessionToken(this,
                new ComponentName(this, PlaybackService.class));
        controllerFuture = new MediaController.Builder(this, token).buildAsync();
        controllerFuture.addListener(() -> {
            try {
                controller = controllerFuture.get();
                playerView.setPlayer(controller);
                hideOverlayWhenPlaying();
                controller.addListener(new Player.Listener() {
                    @Override
                    public void onPlaybackStateChanged(int state) {
                        if (state == Player.STATE_READY) {
                            spinner.setVisibility(View.GONE);
                            thumbOverlay.setVisibility(View.GONE);
                        }
                    }
                });
            } catch (Exception ignored) {}
        }, MoreExecutors.directExecutor());
    }

    private void hideOverlayWhenPlaying() {
        if (controller != null
                && controller.getPlaybackState() == Player.STATE_READY) {
            spinner.setVisibility(View.GONE);
            thumbOverlay.setVisibility(View.GONE);
        }
    }

    private void loadRelated() {
        Yt.Video v = current;
        String query = (v.channel == null || v.channel.isEmpty())
                ? v.title : v.channel;
        List<Yt.Video> cached = Yt.cachedSearch(this, query);
        if (cached != null) renderRelated(cached, v.videoId);
        bg.execute(() -> {
            try {
                List<Yt.Video> results = Yt.search(this, query, 10);
                ui(() -> renderRelated(results, v.videoId));
            } catch (Exception ignored) {}
        });
    }

    private void renderRelated(List<Yt.Video> results, String excludeId) {
        if (relatedBox == null) return;
        relatedBox.removeAllViews();
        // Reuse MainActivity's card builder via a lightweight copy:
        // related rows are compact (thumb left, texts right).
        for (Yt.Video r : results) {
            if (r.videoId.equals(excludeId)) continue;
            relatedBox.addView(relatedRow(r));
        }
    }

    private View relatedRow(Yt.Video r) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(16), dp(8), dp(16), dp(8));
        row.setClickable(true);
        row.setOnClickListener(x -> {
            saveResume();
            current = r;
            Store.addHistory(r);
            recreate();
        });
        FrameLayout thumbWrap = new FrameLayout(this);
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(Ui.CARD);
        thumbWrap.addView(thumb, new FrameLayout.LayoutParams(dp(150), dp(84)));
        if (r.durationSec > 0) {
            TextView dur = tv(Ui.humanDuration(r.durationSec), 11, Ui.TEXT, true);
            dur.setBackground(Ui.rounded(this, Color.argb(200, 0, 0, 0), 6));
            dur.setPadding(dp(5), dp(1), dp(5), dp(1));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.gravity = Gravity.BOTTOM | Gravity.END;
            dlp.setMargins(0, 0, dp(6), dp(6));
            thumbWrap.addView(dur, dlp);
        }
        row.addView(thumbWrap);
        Img.load(this, r.thumbnail, thumb);
        LinearLayout texts = Ui.column(this);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView title = tv(r.title, 14, Ui.TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        String sub = YtFormat.subLine(r.channel, r.viewCount, r.timestampSec,
                System.currentTimeMillis());
        if (!sub.isEmpty()) {
            TextView subView = tv(sub, 12, Ui.MUTED, false);
            subView.setMaxLines(1);
            subView.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(subView);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // ---------------- lock / PiP / lifecycle ----------------
    private void setLocked(boolean on) {
        locked = on;
        lockOverlay.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) toast("🔒 Lock করা হয়েছে");
    }

    private void enterPip() {
        if (!Store.floatingVideo()) {
            toast("Floating video Settings-এ বন্ধ করা আছে।");
            return;
        }
        try {
            PictureInPictureParams.Builder builder =
                    new PictureInPictureParams.Builder()
                            .setAspectRatio(new Rational(16, 9));
            if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(true);
            enterPictureInPictureMode(builder.build());
        } catch (Exception e) {
            toast("এই phone-এ floating window হচ্ছে না।");
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip,
                                              Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPip, newConfig);
        inPip = isInPip;
        playerView.setUseController(!isInPip);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Floating video when leaving the app while playing.
        if (!locked && Store.floatingVideo() && controller != null
                && controller.isPlaying() && !audioOnlyMode) {
            enterPip();
        }
    }

    private void saveResume() {
        if (controller != null && current != null) {
            long pos = controller.getCurrentPosition();
            long dur = controller.getDuration();
            if (dur > 0 && pos > dur - 10000) Store.setResumeMs(current.videoId, 0);
            else Store.setResumeMs(current.videoId, pos);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveResume();
        // Background play: do NOT pause here — phone lock / other apps
        // keep the audio going through PlaybackService.
    }

    @Override
    protected void onDestroy() {
        saveResume();
        if (controllerFuture != null) {
            MediaController.releaseFuture(controllerFuture);
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (locked) {
            toast("আগে 🔓 Unlock চাপুন");
            return;
        }
        super.onBackPressed();
    }

    // ---------------- download ----------------
    /**
     * Download: hand off to Mojahid Downloader when installed (its popup
     * offers every format), otherwise simple in-app download into
     * Downloads/MRTube with a progress notification.
     */
    public static void download(Activity activity, Yt.Video video,
                                boolean audioOnly) {
        if (!audioOnly && isDownloaderInstalled(activity)) {
            try {
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setComponent(new ComponentName(
                        "com.mojahid.downloader",
                        "com.mojahid.downloader.PopupActivity"));
                intent.setType("text/plain");
                intent.putExtra(Intent.EXTRA_TEXT, video.url());
                activity.startActivity(intent);
                return;
            } catch (Exception ignored) {
                // Fall through to in-app download.
            }
        }
        Toast.makeText(activity, "Download শুরু হয়েছে — উপরে notification-এ "
                + "progress দেখবেন।", Toast.LENGTH_LONG).show();
        ExecutorService exec = Executors.newSingleThreadExecutor();
        exec.execute(() -> {
            Context app = activity.getApplicationContext();
            int notifId = 2000 + Math.abs(video.videoId.hashCode() % 1000);
            try {
                File dir = new File(app.getExternalFilesDir(
                        Environment.DIRECTORY_DOWNLOADS), "MRTube");
                String path = Yt.download(app, video, audioOnly, dir,
                        (percent, line) -> notifyProgress(app, notifId,
                                video.title, (int) percent));
                String saved = path == null ? null
                        : publishToDownloads(app, new File(path), audioOnly);
                notifyDone(app, notifId, video.title, saved != null);
            } catch (Exception e) {
                notifyDone(app, notifId, video.title, false);
            }
        });
    }

    private static boolean isDownloaderInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(
                    "com.mojahid.downloader", 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Copy the finished file into public Downloads/MRTube (MediaStore). */
    private static String publishToDownloads(Context ctx, File file,
                                             boolean audioOnly) {
        if (Build.VERSION.SDK_INT < 29) return file.getAbsolutePath();
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, file.getName());
            values.put(MediaStore.Downloads.MIME_TYPE,
                    audioOnly ? "audio/mp4" : "video/mp4");
            values.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/MRTube");
            Uri uri = ctx.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return file.getAbsolutePath();
            try (OutputStream out = ctx.getContentResolver().openOutputStream(uri);
                 FileInputStream in = new FileInputStream(file)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return "Downloads/MRTube/" + file.getName();
        } catch (Exception e) {
            return file.getAbsolutePath();
        }
    }

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm.getNotificationChannel("downloads") == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        "downloads", "Download",
                        NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private static void notifyProgress(Context ctx, int id, String title,
                                       int percent) {
        ensureChannel(ctx);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        nm.notify(id, new NotificationCompat.Builder(ctx, "downloads")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("MRTube download হচ্ছে")
                .setContentText(title)
                .setProgress(100, Math.max(0, Math.min(100, percent)), percent <= 0)
                .setOngoing(true)
                .build());
    }

    private static void notifyDone(Context ctx, int id, String title,
                                   boolean ok) {
        ensureChannel(ctx);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        nm.notify(id, new NotificationCompat.Builder(ctx, "downloads")
                .setSmallIcon(ok ? android.R.drawable.stat_sys_download_done
                        : android.R.drawable.stat_notify_error)
                .setContentTitle(ok ? "Download শেষ ✅" : "Download হয়নি")
                .setContentText(ok ? title + " — Downloads/MRTube-তে আছে"
                        : title + " — আবার চেষ্টা করুন")
                .setAutoCancel(true)
                .build());
    }
}
