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
import android.content.pm.ActivityInfo;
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
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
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
    private static String localUri = null;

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
    private LinearLayout descBox;
    private LinearLayout commentsBox;
    private Button qualityBtn;
    private Button speedBtn;
    private TextView seekHint;
    private java.util.List<Innertube.Quality> qualities;
    private String qualityLabel = "Auto";
    private float speed = 1f;
    private long seekAccumMs = 0;
    private long lastSeekTapAt = 0;
    private boolean inPip = false;
    private LinearLayout controlsTop;
    private LinearLayout centerControls;
    private LinearLayout leftControls;
    private LinearLayout seekRow;
    private SeekBar seekBar;
    private TextView timeCur;
    private TextView timeDur;
    private boolean scrubbing = false;
    private long scrubPreviewMs = 0;
    private boolean swipeScrubbing = false;
    private float swipeDownX = 0, swipeDownY = 0;
    private long swipeStartPosMs = 0;
    private Runnable hideControlsRunnable;
    private Button playPauseBtn;
    private Button prevBtn;
    private Button nextBtn;
    private Button subscribeBtn;
    private ScrollView scrollView;
    private boolean fullscreen = false;
    private java.util.List<Yt.Video> relatedList =
            new java.util.ArrayList<>();
    private static final java.util.List<Yt.Video> prevStack =
            new java.util.ArrayList<>();
    private Runnable sleepRunnable;
    private int sleepMinutes = 0;

    public static void open(Context ctx, Yt.Video video, boolean audioOnly) {
        localUri = null;
        current = video;
        audioOnlyMode = audioOnly;
        Store.init(ctx);
        Store.addHistory(video);
        ctx.startActivity(new Intent(ctx, WatchActivity.class));
    }

    /** Downloaded video from Library: plays offline, no net needed. */
    public static void openLocal(Context ctx, String uri, String title) {
        localUri = uri;
        audioOnlyMode = false;
        Yt.Video v = new Yt.Video();
        v.title = title;
        v.channel = "⬇ Download করা (offline)";
        current = v;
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
        Ui.applyNight(Store.nightMode());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (current == null) {
            finish();
            return;
        }
        buildUi();
        startPlayback();
        if (localUri == null) {
            fetchQualities();
            loadRelated();
            loadDetails();
        }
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
        // Own seek bar below (always draggable). PlayerView's built-in
        // controller auto-hid and could never come back because the
        // gesture layer eats the tap that would re-show it — that is
        // why the seek bar could not be dragged (Mojahid 2026-12-21).
        playerView.setUseController(false);
        playerWrap.addView(playerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
        thumbOverlay = new ImageView(this);
        thumbOverlay.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbOverlay.setClickable(false);
        thumbOverlay.setFocusable(false);
        playerWrap.addView(thumbOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        Img.load(this, v.thumbnail, thumbOverlay);
        spinner = new ProgressBar(this);
        spinner.setClickable(false);
        spinner.setFocusable(false);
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
        Button rotateBtn = smallBtn("⛶ Rotate");
        rotateBtn.setOnClickListener(x -> toggleFullscreen());
        LinearLayout.LayoutParams rotLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rotLp.setMargins(dp(8), 0, 0, 0);
        topBtns.addView(rotateBtn, rotLp);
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
        controlsTop = topBtns;
        // NOTE: added to playerWrap AFTER the gesture layer below,
        // otherwise the gesture layer eats Lock/Floating taps.

        // Gesture layer (above player, below buttons; bottom strip left
        // free so the seek bar can be dragged): double-tap = -/+10s
        // (repeat taps accumulate 20/30s...), long-press = 2x while held,
        // single tap = show/hide controls.
        View gestureLayer = new View(this);
        GestureDetector detector = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent e) {
                        return true;
                    }
                    @Override public boolean onSingleTapConfirmed(
                            MotionEvent e) {
                        boolean show = centerControls.getVisibility()
                                != View.VISIBLE;
                        setControlsVisible(show);
                        return true;
                    }
                    @Override public boolean onDoubleTap(MotionEvent e) {
                        if (controller == null) return true;
                        int width = playerWrap.getWidth();
                        long now = System.currentTimeMillis();
                        if (now - lastSeekTapAt > 900) seekAccumMs = 0;
                        lastSeekTapAt = now;
                        if (e.getX() < width / 2f) {
                            seekAccumMs = Math.min(0, seekAccumMs) - 10000;
                        } else {
                            seekAccumMs = Math.max(0, seekAccumMs) + 10000;
                        }
                        long pos = Math.max(0,
                                controller.getCurrentPosition()
                                        + (seekAccumMs > 0 ? 10000 : -10000));
                        long dur = controller.getDuration();
                        if (dur > 0) pos = Math.min(pos, dur);
                        controller.seekTo(pos);
                        showSeekHint((seekAccumMs > 0 ? "⏩ +" : "⏪ ")
                                + (seekAccumMs / 1000) + " সেকেন্ড");
                        return true;
                    }
                    @Override public void onLongPress(MotionEvent e) {
                        if (controller != null) {
                            controller.setPlaybackSpeed(2f);
                            showSeekHint("⏩ 2x speed (ধরে রাখুন)");
                        }
                    }
                });
        gestureLayer.setOnTouchListener((view, e) -> {
            // Horizontal finger drag on the video = scrub forward/back
            // with live time preview; release seeks.
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                swipeDownX = e.getX();
                swipeDownY = e.getY();
                swipeScrubbing = false;
                swipeStartPosMs = controller != null
                        ? controller.getCurrentPosition() : 0;
            } else if (e.getAction() == MotionEvent.ACTION_MOVE
                    && controller != null && controller.getDuration() > 0) {
                float dx = e.getX() - swipeDownX;
                float dy = e.getY() - swipeDownY;
                if (!swipeScrubbing && Math.abs(dx) > dp(24)
                        && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    swipeScrubbing = true;
                    scrubbing = true;
                    cancelHideControls();
                    setControlsVisible(true);
                }
                if (swipeScrubbing) {
                    long dur = controller.getDuration();
                    scrubPreviewMs = SeekMath.swipePosition(
                            swipeStartPosMs, dx, playerWrap.getWidth(), dur);
                    showScrubPreview(scrubPreviewMs, dur,
                            scrubPreviewMs - swipeStartPosMs);
                    return true;
                }
            } else if ((e.getAction() == MotionEvent.ACTION_UP
                    || e.getAction() == MotionEvent.ACTION_CANCEL)
                    && swipeScrubbing) {
                swipeScrubbing = false;
                scrubbing = false;
                if (controller != null
                        && e.getAction() == MotionEvent.ACTION_UP) {
                    controller.seekTo(scrubPreviewMs);
                }
                uiHandler.postDelayed(
                        () -> seekHint.setVisibility(View.GONE), 600);
                scheduleHideControls();
                return true;
            }
            boolean handled = detector.onTouchEvent(e);
            if (e.getAction() == MotionEvent.ACTION_UP
                    || e.getAction() == MotionEvent.ACTION_CANCEL) {
                if (controller != null
                        && controller.getPlaybackParameters().speed == 2f
                        && speed != 2f) {
                    controller.setPlaybackSpeed(speed);
                }
            }
            return handled;
        });
        FrameLayout.LayoutParams gestureLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        gestureLp.bottomMargin = dp(64); // seek bar strip stays free
        playerWrap.addView(gestureLayer, gestureLp);
        seekHint = tv("", 16, Ui.TEXT, true);
        seekHint.setGravity(Gravity.CENTER);
        seekHint.setBackgroundColor(Color.argb(160, 0, 0, 0));
        seekHint.setPadding(dp(16), dp(10), dp(16), dp(10));
        seekHint.setVisibility(View.GONE);
        seekHint.setClickable(false);
        seekHint.setFocusable(false);
        FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.gravity = Gravity.CENTER;
        playerWrap.addView(seekHint, hintLp);

        // Center controls ABOVE gesture layer: prev / pause / next.
        centerControls = new LinearLayout(this);
        centerControls.setOrientation(LinearLayout.HORIZONTAL);
        centerControls.setGravity(Gravity.CENTER);
        prevBtn = centerBtn("⏮");
        prevBtn.setOnClickListener(x -> playPrevious());
        centerControls.addView(prevBtn);
        playPauseBtn = centerBtn("⏸");
        playPauseBtn.setTextSize(30);
        playPauseBtn.setOnClickListener(x -> togglePlayPause());
        LinearLayout.LayoutParams ppLp = new LinearLayout.LayoutParams(
                dp(72), dp(72));
        ppLp.setMargins(dp(28), 0, dp(28), 0);
        centerControls.addView(playPauseBtn, ppLp);
        nextBtn = centerBtn("⏭");
        nextBtn.setOnClickListener(x -> playNext());
        centerControls.addView(nextBtn);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        centerLp.gravity = Gravity.CENTER;
        playerWrap.addView(centerControls, centerLp);
        // Top buttons last-but-one (above gesture), lock overlay on top.
        playerWrap.addView(controlsTop, topLp);

        // Quality + speed buttons, top-left over the player.
        LinearLayout leftBtns = new LinearLayout(this);
        leftBtns.setOrientation(LinearLayout.HORIZONTAL);
        qualityBtn = smallBtn("⚙ Auto ▾");
        qualityBtn.setOnClickListener(x -> showQualityDialog());
        leftBtns.addView(qualityBtn);
        speedBtn = smallBtn("1x ▾");
        speedBtn.setOnClickListener(x -> showSpeedDialog());
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.setMargins(dp(8), 0, 0, 0);
        leftBtns.addView(speedBtn, spLp);
        FrameLayout.LayoutParams leftLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        leftLp.gravity = Gravity.TOP | Gravity.START;
        leftLp.setMargins(dp(10), dp(10), 0, 0);
        leftControls = leftBtns;
        playerWrap.addView(leftBtns, leftLp);

        // Own seek bar: ABOVE gesture layer, bottom strip. Thumb and
        // track both draggable/tappable; time preview while dragging;
        // controls stay visible while scrubbing.
        seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekRow.setBackgroundColor(Color.argb(140, 0, 0, 0));
        seekRow.setPadding(dp(12), 0, dp(12), 0);
        timeCur = tv("0:00", 12, Ui.TEXT, true);
        seekRow.addView(timeCur);
        seekBar = new SeekBar(this);
        seekBar.setMax(SeekMath.MAX);
        seekBar.setProgressTintList(android.content.res.ColorStateList
                .valueOf(Color.parseColor("#ff0033")));
        seekBar.setThumbTintList(android.content.res.ColorStateList
                .valueOf(Color.parseColor("#ff0033")));
        seekBar.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(
                            SeekBar bar, int progress, boolean fromUser) {
                        if (!fromUser || controller == null) return;
                        long dur = controller.getDuration();
                        if (dur <= 0) return;
                        scrubPreviewMs = SeekMath.positionFor(progress, dur);
                        showScrubPreview(scrubPreviewMs, dur,
                                scrubPreviewMs
                                        - controller.getCurrentPosition());
                    }
                    @Override public void onStartTrackingTouch(SeekBar bar) {
                        scrubbing = true;
                        cancelHideControls();
                        setControlsVisible(true);
                    }
                    @Override public void onStopTrackingTouch(SeekBar bar) {
                        scrubbing = false;
                        if (controller != null
                                && controller.getDuration() > 0) {
                            controller.seekTo(scrubPreviewMs);
                        }
                        uiHandler.postDelayed(
                                () -> seekHint.setVisibility(View.GONE), 600);
                        scheduleHideControls();
                    }
                });
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        seekLp.setMargins(dp(8), 0, dp(8), 0);
        seekRow.addView(seekBar, seekLp);
        timeDur = tv("0:00", 12, Ui.MUTED, false);
        seekRow.addView(timeDur);
        FrameLayout.LayoutParams seekRowLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        seekRowLp.gravity = Gravity.BOTTOM;
        playerWrap.addView(seekRow, seekRowLp);
        startSeekTicker();
        scheduleHideControls();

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
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(playerWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));

        ScrollView scroll = new ScrollView(this);
        scrollView = scroll;
        LinearLayout page = Ui.column(this);
        page.setPadding(dp(16), dp(14), dp(16), dp(24));

        TextView title = tv(v.title, 17, Ui.TEXT, true);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        page.addView(title);
        String sub = YtFormat.subLine(v.channel, v.viewCount, v.timestampSec,
                System.currentTimeMillis());
        if (!sub.isEmpty()) page.addView(tv(sub, 13, Ui.MUTED, false));

        // Channel row: real logo + name + Subscribe (local follow).
        LinearLayout chanRow = new LinearLayout(this);
        chanRow.setOrientation(LinearLayout.HORIZONTAL);
        chanRow.setGravity(Gravity.CENTER_VERTICAL);
        chanRow.setPadding(0, dp(12), 0, 0);
        View chanAvatar = Ui.avatar(this, v.channel, v.avatarUrl, 42);
        chanAvatar.setClickable(true);
        chanAvatar.setOnClickListener(x -> ChannelActivity.open(
                this, v.channelId, v.channel, v.avatarUrl));
        chanRow.addView(chanAvatar);
        TextView chanName = tv(v.channel, 15, Ui.TEXT, true);
        chanName.setPadding(dp(12), 0, dp(8), 0);
        chanName.setMaxLines(1);
        chanName.setEllipsize(TextUtils.TruncateAt.END);
        chanName.setClickable(true);
        chanName.setOnClickListener(x -> ChannelActivity.open(
                this, v.channelId, v.channel, v.avatarUrl));
        chanRow.addView(chanName, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        subscribeBtn = actionBtn(subscribeLabel());
        subscribeBtn.setOnClickListener(x -> {
            boolean now = Store.toggleSubscribe(v);
            subscribeBtn.setText(subscribeLabel());
            toast(now ? "🔔 " + v.channel + " follow করা হয়েছে — "
                    + "নতুন ভিডিও সাবস্ক্রিপশন tab-এ আসবে"
                    : "Follow বন্ধ করা হয়েছে");
        });
        chanRow.addView(subscribeBtn);
        page.addView(chanRow);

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
        Button later = actionBtn(Store.isWatchLater(v.videoId)
                ? "⏰ পরে দেখার list-এ আছে" : "⏰ পরে দেখব");
        later.setOnClickListener(x -> {
            boolean now = Store.toggleWatchLater(v);
            later.setText(now ? "⏰ পরে দেখার list-এ আছে" : "⏰ পরে দেখব");
            toast(now ? "পরে দেখার list-এ রাখা হয়েছে (Library tab)"
                    : "List থেকে সরানো হয়েছে");
        });
        actions2.addView(later, gapLp());
        Button sleep = actionBtn("🌙 Sleep timer");
        sleep.setOnClickListener(x -> showSleepDialog());
        actions2.addView(sleep, gapLp());
        Button dlAudio = actionBtn("↓ MP3/M4A নামান");
        dlAudio.setOnClickListener(x -> download(this, v, true));
        LinearLayout.LayoutParams dlAudioLp = gapLp();
        actions2.addView(dlAudio, dlAudioLp);
        page.addView(actions2);

        descBox = Ui.column(this);
        page.addView(descBox);
        commentsBox = Ui.column(this);
        page.addView(commentsBox);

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
        // Elapsed seconds: never a silent endless spinner.
        long startedAt = System.currentTimeMillis();
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (spinner.getVisibility() != View.VISIBLE) return;
                long sec = (System.currentTimeMillis() - startedAt) / 1000;
                statusText.setText("ভিডিও আনা হচ্ছে… " + sec + " সেকেন্ড"
                        + (sec >= 8
                                ? " — net ধীর হলে একটু সময় লাগতে পারে" : ""));
                uiHandler.postDelayed(this, 1000);
            }
        };
        uiHandler.postDelayed(tick, 1000);
        if (localUri != null) {
            Innertube.Stream local = new Innertube.Stream();
            local.url = localUri;
            playStream(local);
            statusText.setText("⬇ Offline চলছে — net লাগবে না");
            return;
        }
        bg.execute(() -> {
            try {
                Innertube.Stream stream =
                        Yt.playStream(this, v.url(), audioOnlyMode);
                if (Store.dataSaver() && !audioOnlyMode) {
                    // Data saver: 240p/144p if the video has it.
                    try {
                        for (Innertube.Quality q
                                : Innertube.qualities(v.videoId)) {
                            if (q.height <= 240) {
                                stream.url = q.videoUrl;
                                stream.audioUrl = q.audioUrl;
                                stream.height = q.height;
                                break;
                            }
                        }
                    } catch (Exception ignored) {}
                }
                ui(() -> playStream(stream));
            } catch (Exception e) {
                String raw = String.valueOf(e.getMessage());
                ui(() -> {
                    spinner.setVisibility(View.GONE);
                    statusText.setText(Errors.friendly(raw));
                    new AlertDialog.Builder(this)
                            .setTitle("ভিডিও চলল না")
                            .setMessage(Errors.friendly(raw) + "\n\nকারণ (Muse-কে পাঠান):\n" + Innertube.lastPlayerLog)
                            .setPositiveButton("আবার চেষ্টা করুন",
                                    (d, w) -> startPlayback())
                            .setNeutralButton("🎵 Audio only চালান",
                                    (d, w) -> {
                                        audioOnlyMode = true;
                                        startPlayback();
                                    })
                            .setNegativeButton("↓ Download করুন",
                                    (d, w) -> download(this, v, false))
                            .show();
                });
            }
        });
    }

    private void playStream(Innertube.Stream stream) {
        Yt.Video v = current;
        PlaybackService.streamUri = stream.url;
        PlaybackService.audioUri = stream.audioUrl;
        PlaybackService.isHls = stream.isHls;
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
                            // 🎵 গান mode: big artwork stays on screen.
                            thumbOverlay.setVisibility(audioOnlyMode
                                    ? View.VISIBLE : View.GONE);
                        }
                        updatePlayPauseIcon();
                        if (state == Player.STATE_ENDED
                                && Store.autoplayNext() && !locked) {
                            playNext();
                        }
                    }

                    @Override
                    public void onIsPlayingChanged(boolean isPlaying) {
                        updatePlayPauseIcon();
                    }
                });
            } catch (Exception ignored) {}
        }, MoreExecutors.directExecutor());
    }

    private void hideOverlayWhenPlaying() {
        if (controller != null
                && controller.getPlaybackState() == Player.STATE_READY) {
            spinner.setVisibility(View.GONE);
            thumbOverlay.setVisibility(audioOnlyMode
                    ? View.VISIBLE : View.GONE);
        }
    }

    private void showSeekHint(String text) {
        seekHint.setText(text);
        seekHint.setVisibility(View.VISIBLE);
        uiHandler.removeCallbacksAndMessages("hint");
        uiHandler.postDelayed(() -> seekHint.setVisibility(View.GONE), 800);
    }

    /** Description (expandable, links + timestamps) + comments. */
    private void loadDetails() {
        Yt.Video v = current;
        bg.execute(() -> {
            try {
                Innertube.Details d = Innertube.details(v.videoId);
                ui(() -> renderDetails(d));
            } catch (Exception e) {
                ui(() -> {
                    if (commentsBox != null) {
                        commentsBox.removeAllViews();
                        TextView t = tv("💬 Comment আনা যায়নি — "
                                + "net ধীর হলে এমন হতে পারে।",
                                13, Ui.MUTED, false);
                        t.setPadding(0, dp(16), 0, 0);
                        commentsBox.addView(t);
                    }
                });
            }
        });
    }

    private void renderDetails(Innertube.Details d) {
        if (descBox == null) return;
        descBox.removeAllViews();
        if (d.description != null && !d.description.trim().isEmpty()) {
            TextView head = tv("📝 বিবরণ", 16, Ui.TEXT, true);
            head.setPadding(0, dp(20), 0, dp(6));
            descBox.addView(head);
            TextView body = tv("", 13, Ui.MUTED, false);
            body.setText(linkify(d.description.trim()));
            body.setMovementMethod(
                    android.text.method.LinkMovementMethod.getInstance());
            body.setMaxLines(3);
            body.setEllipsize(TextUtils.TruncateAt.END);
            descBox.addView(body);
            Button more = actionBtn("আরো দেখুন ▾");
            more.setOnClickListener(x -> {
                boolean collapsed = body.getMaxLines() == 3;
                body.setMaxLines(collapsed ? Integer.MAX_VALUE : 3);
                more.setText(collapsed ? "কম দেখুন ▴" : "আরো দেখুন ▾");
            });
            LinearLayout.LayoutParams mlp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.setMargins(0, dp(8), 0, 0);
            descBox.addView(more, mlp);
        }
        commentsBox.removeAllViews();
        TextView chead = tv("💬 Comment", 16, Ui.TEXT, true);
        chead.setPadding(0, dp(20), 0, dp(8));
        commentsBox.addView(chead);
        if (d.comments.isEmpty()) {
            commentsBox.addView(tv("Comment পাওয়া যায়নি — এই ভিডিওতে "
                    + "comment বন্ধ থাকতে পারে।", 13, Ui.MUTED, false));
            return;
        }
        for (Innertube.Comment c : d.comments) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(8), 0, dp(8));
            row.addView(Ui.avatar(this, c.author, c.avatarUrl, 36));
            LinearLayout texts = Ui.column(this);
            texts.setPadding(dp(10), 0, 0, 0);
            texts.addView(tv(c.author + (c.time.isEmpty()
                    ? "" : "  •  " + c.time), 12, Ui.MUTED, true));
            texts.addView(tv(c.text, 14, Ui.TEXT, false));
            if (!c.likes.isEmpty() && !"0".equals(c.likes)) {
                texts.addView(tv("👍 " + c.likes, 12, Ui.MUTED, false));
            }
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            commentsBox.addView(row);
        }
    }

    /** URLs open in browser; timestamps (1:23 / 1:02:03) seek. */
    private CharSequence linkify(String text) {
        android.text.SpannableString span =
                new android.text.SpannableString(text);
        java.util.regex.Matcher url = java.util.regex.Pattern
                .compile("https?://[^\\s]+").matcher(text);
        while (url.find()) {
            span.setSpan(new android.text.style.URLSpan(url.group()),
                    url.start(), url.end(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        java.util.regex.Matcher ts = java.util.regex.Pattern
                .compile("(?<![0-9:])(?:(\\d+):)?([0-5]?\\d):([0-5]\\d)(?![0-9:])")
                .matcher(text);
        while (ts.find()) {
            long sec = (ts.group(1) == null ? 0
                    : Long.parseLong(ts.group(1)) * 3600)
                    + Long.parseLong(ts.group(2)) * 60
                    + Long.parseLong(ts.group(3));
            final long seekMs = sec * 1000;
            span.setSpan(new android.text.style.ClickableSpan() {
                @Override public void onClick(View widget) {
                    if (controller != null) controller.seekTo(seekMs);
                }
            }, ts.start(), ts.end(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return span;
    }

    private void fetchQualities() {
        Yt.Video v = current;
        bg.execute(() -> {
            try {
                java.util.List<Innertube.Quality> qs =
                        Innertube.qualities(v.videoId);
                ui(() -> {
                    qualities = qs;
                    if (!qs.isEmpty() && "Auto".equals(qualityLabel)) {
                        int autoH = 0;
                        for (Innertube.Quality q : qs) {
                            if (q.height == 360) { autoH = 360; break; }
                        }
                        if (autoH == 0) {
                            for (Innertube.Quality q : qs) {
                                if (q.height <= 480) {
                                    autoH = q.height; break;
                                }
                            }
                        }
                        if (autoH == 0) autoH = qs.get(qs.size() - 1).height;
                        qualityBtn.setText("⚙ Auto " + autoH + "p ▾");
                    }
                });
            } catch (Exception ignored) {}
        });
    }

    private void showQualityDialog() {
        if (qualities == null || qualities.isEmpty()) {
            toast("Quality list আনা হচ্ছে… একটু পরে আবার চাপুন");
            fetchQualities();
            return;
        }
        String[] labels = new String[qualities.size() + 1];
        labels[0] = "Auto (360p থেকে শুরু, net ভালো হলে বাড়বে)";
        for (int i = 0; i < qualities.size(); i++) {
            labels[i + 1] = qualities.get(i).label;
        }
        new AlertDialog.Builder(this)
                .setTitle("Quality বাছুন (YouTube-এ যা আছে)")
                .setItems(labels, (d, which) -> {
                    if (which == 0) {
                        qualityLabel = "Auto";
                        qualityBtn.setText("⚙ Auto ▾");
                        startPlayback();
                    } else {
                        Innertube.Quality q = qualities.get(which - 1);
                        qualityLabel = q.label;
                        qualityBtn.setText("⚙ " + q.label + " ▾");
                        playQuality(q);
                    }
                })
                .show();
    }

    private void playQuality(Innertube.Quality q) {
        Yt.Video v = current;
        long pos = controller != null ? controller.getCurrentPosition()
                : Store.resumeMs(v.videoId);
        PlaybackService.streamUri = q.videoUrl;
        PlaybackService.audioUri = q.audioUrl;
        PlaybackService.title = v.title;
        PlaybackService.artist = v.channel;
        PlaybackService.thumb = v.thumbnail;
        PlaybackService.startPositionMs = pos;
        Intent svc = new Intent(this, PlaybackService.class)
                .setAction("LOAD");
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        connectController();
        spinner.setVisibility(View.VISIBLE);
        statusText.setText("⚙ " + q.label + " quality-তে বদলানো হচ্ছে…");
    }

    private void showSpeedDialog() {
        float[] speeds = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f,
                2f, 2.5f, 3f};
        String[] labels = {"0.25x", "0.5x", "0.75x", "1x (স্বাভাবিক)",
                "1.25x", "1.5x", "1.75x", "2x", "2.5x", "3x",
                "⏩ ৩০ সেকেন্ড টানুন", "⏩ ১ মিনিট টানুন",
                "⏩ ৫ মিনিট টানুন", "⏪ ৩০ সেকেন্ড পিছনে"};
        new AlertDialog.Builder(this)
                .setTitle("Speed / টানা")
                .setItems(labels, (d, which) -> {
                    if (controller == null) return;
                    if (which < speeds.length) {
                        speed = speeds[which];
                        controller.setPlaybackSpeed(speed);
                        speedBtn.setText(labels[which]
                                .replace(" (স্বাভাবিক)", "") + " ▾");
                    } else {
                        long jump = which == 10 ? 30000
                                : which == 11 ? 60000
                                : which == 12 ? 300000 : -30000;
                        long pos = Math.max(0,
                                controller.getCurrentPosition() + jump);
                        long dur = controller.getDuration();
                        if (dur > 0) pos = Math.min(pos, dur);
                        controller.seekTo(pos);
                    }
                })
                .show();
    }

    private void loadRelated() {
        Yt.Video v = current;
        String query = (v.channel == null || v.channel.isEmpty())
                ? v.title : v.channel;
        List<Yt.Video> cached = Yt.cachedSearch(this, query);
        if (cached != null) renderRelated(cached, v.videoId);
        bg.execute(() -> {
            try {
                List<Yt.Video> rel = Yt.related(v.videoId, 10);
                if (rel != null && !rel.isEmpty()) {
                    ui(() -> renderRelated(rel, v.videoId));
                    return;
                }
                List<Yt.Video> results = Yt.search(this, query, 10);
                ui(() -> renderRelated(results, v.videoId));
            } catch (Exception ignored) {}
        });
    }

    private void renderRelated(List<Yt.Video> results, String excludeId) {
        if (relatedBox == null) return;
        relatedList = new java.util.ArrayList<>();
        for (Yt.Video r : results) {
            if (!r.videoId.equals(excludeId)) relatedList.add(r);
        }
        Yt.prefetchStreams(relatedList, 3);
        updatePlayPauseIcon();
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
            navigateTo(r, true);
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
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(
                dp(36), dp(36));
        avLp.setMargins(dp(8), 0, 0, 0);
        row.addView(Ui.avatar(this, r.channel, r.avatarUrl, 36), avLp);
        return row;
    }

    private Button centerBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(24);
        b.setTextColor(Ui.TEXT);
        b.setAllCaps(false);
        b.setBackground(Ui.rounded(this, Color.argb(150, 0, 0, 0), 99));
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(56), dp(56));
        b.setLayoutParams(lp);
        return b;
    }

    private void setControlsVisible(boolean show) {
        int vis = show ? View.VISIBLE : View.GONE;
        centerControls.setVisibility(vis);
        controlsTop.setVisibility(vis);
        if (leftControls != null) leftControls.setVisibility(vis);
        if (seekRow != null) seekRow.setVisibility(vis);
        updatePlayPauseIcon();
        if (show && !scrubbing) scheduleHideControls();
        else cancelHideControls();
    }

    private void cancelHideControls() {
        if (hideControlsRunnable != null) {
            uiHandler.removeCallbacks(hideControlsRunnable);
            hideControlsRunnable = null;
        }
    }

    private void scheduleHideControls() {
        cancelHideControls();
        hideControlsRunnable = () -> {
            if (!scrubbing && !locked && controller != null
                    && controller.isPlaying()) {
                setControlsVisible(false);
            }
        };
        uiHandler.postDelayed(hideControlsRunnable, 4000);
    }

    private void showScrubPreview(long posMs, long durMs, long deltaMs) {
        timeCur.setText(SeekMath.fmtTime(posMs));
        timeDur.setText(SeekMath.fmtTime(durMs));
        if (seekBar != null) {
            seekBar.setProgress(SeekMath.progressFor(posMs, durMs));
        }
        seekHint.setText((deltaMs >= 0 ? "⏩ " : "⏪ ")
                + SeekMath.fmtTime(posMs) + " / "
                + SeekMath.fmtTime(durMs)
                + "  (" + SeekMath.fmtDelta(deltaMs) + ")");
        seekHint.setVisibility(View.VISIBLE);
        uiHandler.removeCallbacksAndMessages("hint");
    }

    private void startSeekTicker() {
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (controller != null && !scrubbing) {
                    long dur = controller.getDuration();
                    long pos = controller.getCurrentPosition();
                    if (dur > 0 && seekBar != null) {
                        seekBar.setProgress(
                                SeekMath.progressFor(pos, dur));
                        timeCur.setText(SeekMath.fmtTime(pos));
                        timeDur.setText(SeekMath.fmtTime(dur));
                    }
                }
                uiHandler.postDelayed(this, 500);
            }
        };
        uiHandler.postDelayed(tick, 500);
    }

    private void updatePlayPauseIcon() {
        if (playPauseBtn == null) return;
        boolean playing = controller != null && controller.isPlaying();
        playPauseBtn.setText(playing ? "⏸" : "▶");
        prevBtn.setAlpha(prevStack.isEmpty() ? 0.35f : 1f);
        nextBtn.setAlpha(relatedList.isEmpty() ? 0.35f : 1f);
    }

    private void togglePlayPause() {
        if (controller == null) {
            toast("ভিডিও এখনো আসছে…");
            return;
        }
        if (controller.isPlaying()) controller.pause();
        else controller.play();
        updatePlayPauseIcon();
    }

    private String subscribeLabel() {
        return Store.isSubscribed(current.channelId, current.channel)
                ? "🔔 Following" : "Subscribe";
    }

    private void navigateTo(Yt.Video next, boolean pushPrev) {
        saveResume();
        if (pushPrev && current != null
                && !current.videoId.equals(next.videoId)) {
            prevStack.removeIf(x -> x.videoId.equals(current.videoId));
            prevStack.add(current);
            while (prevStack.size() > 20) prevStack.remove(0);
        }
        current = next;
        Store.addHistory(next);
        recreate();
    }

    private void playNext() {
        // Watch-later queue first, then related.
        java.util.List<Yt.Video> later = Store.watchLater();
        for (Yt.Video v : later) {
            if (!v.videoId.equals(current.videoId)) {
                Store.removeWatchLater(current.videoId);
                toast("⏭ পরের ভিডিও: " + v.title);
                navigateTo(v, true);
                return;
            }
        }
        if (!relatedList.isEmpty()) {
            toast("⏭ পরের ভিডিও চলছে");
            navigateTo(relatedList.get(0), true);
        } else {
            toast("পরের ভিডিও এখনো আসেনি — একটু পরে আবার চাপুন");
            loadRelated();
        }
    }

    private void playPrevious() {
        if (prevStack.isEmpty()) {
            toast("আগের ভিডিও নেই");
            return;
        }
        Yt.Video prev = prevStack.remove(prevStack.size() - 1);
        navigateTo(prev, false);
    }

    private void toggleFullscreen() {
        fullscreen = !fullscreen;
        if (fullscreen) {
            setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            scrollView.setVisibility(View.GONE);
            playerWrap.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_FULLSCREEN);
        } else {
            setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            scrollView.setVisibility(View.VISIBLE);
            int w = getResources().getDisplayMetrics().widthPixels;
            playerWrap.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
            getWindow().clearFlags(
                    WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
        setControlsVisible(true);
    }

    private void showSleepDialog() {
        String[] labels = {"বন্ধ", "১৫ মিনিট", "৩০ মিনিট", "৬০ মিনিট"};
        new AlertDialog.Builder(this)
                .setTitle("🌙 Sleep timer — সময় হলে নিজে বন্ধ হবে")
                .setItems(labels, (d, which) -> {
                    if (sleepRunnable != null) {
                        uiHandler.removeCallbacks(sleepRunnable);
                    }
                    sleepMinutes = which == 1 ? 15 : which == 2 ? 30
                            : which == 3 ? 60 : 0;
                    if (sleepMinutes == 0) {
                        toast("Sleep timer বন্ধ");
                        return;
                    }
                    toast("🌙 " + sleepMinutes
                            + " মিনিট পর ভিডিও নিজে বন্ধ হবে");
                    sleepRunnable = () -> {
                        if (controller != null) controller.pause();
                        updatePlayPauseIcon();
                        toast("🌙 Sleep timer: ভিডিও বন্ধ করা হয়েছে");
                    };
                    uiHandler.postDelayed(sleepRunnable,
                            sleepMinutes * 60L * 1000);
                })
                .show();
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
        uiHandler.removeCallbacksAndMessages(null);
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
        if (fullscreen) {
            toggleFullscreen();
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
