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
import android.graphics.drawable.GradientDrawable;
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
import androidx.media3.ui.AspectRatioFrameLayout;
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
    private static boolean resumeExisting = false;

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
    private volatile String retryMsg = "";
    private volatile long playStartedAtMs = 0;
    private String qualityLabel = "Auto";
    private float speed = 1f;
    private long seekAccumMs = 0;
    private long lastSeekTapAt = 0;
    private boolean inPip = false;
    private LinearLayout controlsTop;
    private LinearLayout centerControls;
    private LinearLayout leftControls;
    private View topScrim;
    private View bottomScrim;
    private Button zoomBtn;
    private Button lockBtn;
    private Button rotateBtn;
    private Button pipBtn;
    private boolean zoomed = false;
    private LinearLayout rootLayout;
    private LinearLayout seekRow;
    private SeekBar seekBar;
    private TextView timeCur;
    private TextView timeDur;
    private boolean scrubbing = false;
    private long scrubPreviewMs = 0;
    private boolean swipeScrubbing = false;
    private float swipeDownX = 0, swipeDownY = 0;
    // 0 none, 1 seek, 2 volume (right), 3 brightness (left), 4 mini
    private int gestureMode = 0;
    private float gestureStartFrac = 0;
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
    // Black-screen watchdog (v1.9): thumbnail stays until the first
    // frame actually renders; no frame in ~4.5s = auto-fallback.
    private int loadGen = 0;
    private int frameGen = -1;
    private boolean deferredLoadsDone = false;
    private boolean blackFallbackDone = false;
    private boolean blackCheckExtended = false;
    private String prevUri = null;
    private String prevAudio = null;
    private String prevLabel = null;
    // Low-network auto quality (v1.9)
    private int currentHeight = 360;
    private int chosenHeight = 360;
    private int actualHeight = 0;
    private boolean manualQuality = false;
    private int stallCount = 0;
    private int healthyCount = 0;
    private long lastStepAt = 0;
    private boolean autoAudioDone = false;
    private int sleepMinutes = 0;
    private Button restartBtn;
    private long lastRxBytes = -1;
    private long lastRxAt = 0;

    public static void open(Context ctx, Yt.Video video, boolean audioOnly) {
        resumeExisting = false;
        localUri = null;
        current = video;
        audioOnlyMode = audioOnly;
        Store.init(ctx);
        Store.addHistory(video);
        ctx.startActivity(new Intent(ctx, WatchActivity.class));
    }

    /** Mini player tap: back to watch page WITHOUT restarting stream. */
    public static void openResume(Context ctx, Yt.Video video,
                                  boolean audioOnly) {
        resumeExisting = true;
        localUri = null;
        current = video;
        audioOnlyMode = audioOnly;
        Store.init(ctx);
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
        Innertube.setCodecSupport(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (current == null) {
            finish();
            return;
        }
        buildUi();
        uiHandler.postDelayed(this::netMonitor, 4000);
        boolean resume = resumeExisting
                && PlaybackService.streamUri != null
                && PlaybackService.miniVideo != null
                && current.videoId.equals(PlaybackService.miniVideo.videoId);
        resumeExisting = false;
        if (resume) {
            // Same stream keeps playing; just re-attach the surface.
            spinner.setVisibility(View.GONE);
            thumbOverlay.setVisibility(audioOnlyMode
                    ? View.VISIBLE : View.GONE);
            statusText.setText("🔒 Phone lock করলেও audio চলবে");
            connectController();
        } else {
            startPlayback();
        }
        if (localUri == null) {
            // v2.7: qualities/related/comments load STRICTLY
            // after the first frame. The old 12s fallback fired
            // while a slow resolve was still running (screenshot
            // 2026-12-22 15:35: comments loaded, video at 29s
            // not started) and stole the slow net from the
            // stream. No first frame = no deferred loads.
            if (resume) uiHandler.postDelayed(this::loadDeferred, 3000);
        }
    }

    private void loadDeferred() {
        if (deferredLoadsDone || localUri != null || isFinishing()) {
            return;
        }
        deferredLoadsDone = true;
        fetchQualities();
        loadRelated();
        loadDetails();
    }

    private void buildUi() {
        Yt.Video v = current;
        LinearLayout root = Ui.column(this);
        rootLayout = root;
        root.setBackgroundColor(Color.BLACK);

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
        // PlayerView must fill playerWrap in BOTH orientations.
        // v1.6 gave it a fixed portrait height (width*9/16), so in
        // landscape the wrap grew full-screen but the video stayed
        // small at the top and controls floated in black (Mojahid's
        // 2026-12-21 20:10 screenshot).
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerWrap.addView(playerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        thumbOverlay = new ImageView(this);
        thumbOverlay.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbOverlay.setClickable(false);
        thumbOverlay.setFocusable(false);
        playerWrap.addView(thumbOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        Img.load(this, v.thumbnail, thumbOverlay);
        // YouTube-style gradient scrims: controls sit ON the video.
        topScrim = scrim(true);
        FrameLayout.LayoutParams tsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(84));
        tsLp.gravity = Gravity.TOP;
        playerWrap.addView(topScrim, tsLp);
        bottomScrim = scrim(false);
        FrameLayout.LayoutParams bsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(96));
        bsLp.gravity = Gravity.BOTTOM;
        playerWrap.addView(bottomScrim, bsLp);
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
        zoomBtn = smallBtn("⤢");
        zoomBtn.setOnClickListener(x -> toggleZoom());
        topBtns.addView(zoomBtn);
        lockBtn = smallBtn("🔒");
        LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lockLp.setMargins(dp(6), 0, 0, 0);
        lockBtn.setLayoutParams(lockLp);
        lockBtn.setOnClickListener(x -> setLocked(true));
        topBtns.addView(lockBtn);
        // v2.4 (Mojahid): rotate/fullscreen lives at the video's
        // bottom-right corner like YouTube — created here, added to
        // playerWrap after the seek row below. NOT in the top row.
        rotateBtn = smallBtn("⛶");
        rotateBtn.setTextSize(20);
        rotateBtn.setPadding(0, 0, 0, 0);
        rotateBtn.setMinWidth(0);
        rotateBtn.setMinimumWidth(0);
        rotateBtn.setMinHeight(0);
        rotateBtn.setMinimumHeight(0);
        rotateBtn.setContentDescription("Rotate / Fullscreen");
        rotateBtn.setOnClickListener(x -> toggleFullscreen());
        pipBtn = smallBtn("▣");
        pipBtn.setOnClickListener(x -> enterPip());
        LinearLayout.LayoutParams pipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pipLp.setMargins(dp(6), 0, 0, 0);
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
            // Zones: horizontal drag = seek; vertical LEFT third =
            // brightness, RIGHT third = volume, CENTRE swipe down =
            // mini player (portrait) / exit fullscreen. Touch-lock
            // overlay sits above this layer, so locked = no gestures.
            float dx = e.getX() - swipeDownX;
            float dy = e.getY() - swipeDownY;
            int pw = Math.max(1, playerWrap.getWidth());
            int ph = Math.max(1, playerWrap.getHeight());
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                swipeDownX = e.getX();
                swipeDownY = e.getY();
                swipeScrubbing = false;
                gestureMode = 0;
                swipeStartPosMs = controller != null
                        ? controller.getCurrentPosition() : 0;
            } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                if (gestureMode == 0 && Math.hypot(dx, dy) > dp(24)) {
                    if (Math.abs(dx) > Math.abs(dy) * 1.5f
                            && controller != null
                            && controller.getDuration() > 0) {
                        gestureMode = 1;
                        swipeScrubbing = true;
                        scrubbing = true;
                        cancelHideControls();
                        setControlsVisible(true);
                    } else if (Math.abs(dy) > Math.abs(dx)) {
                        float x = swipeDownX;
                        if (x < pw / 3f) {
                            gestureMode = 3;
                            float b = getWindow().getAttributes()
                                    .screenBrightness;
                            gestureStartFrac = b < 0 ? 0.5f : b;
                        } else if (x > pw * 2f / 3f) {
                            gestureMode = 2;
                            android.media.AudioManager am =
                                    (android.media.AudioManager)
                                    getSystemService(AUDIO_SERVICE);
                            int max = am.getStreamMaxVolume(
                                    android.media.AudioManager
                                            .STREAM_MUSIC);
                            gestureStartFrac = max == 0 ? 0
                                    : am.getStreamVolume(android.media
                                            .AudioManager.STREAM_MUSIC)
                                            / (float) max;
                        } else if (dy > 0) {
                            gestureMode = 4;
                        }
                    }
                }
                if (gestureMode == 1 && controller != null) {
                    long dur = controller.getDuration();
                    scrubPreviewMs = SeekMath.swipePosition(
                            swipeStartPosMs, dx, pw, dur);
                    showScrubPreview(scrubPreviewMs, dur,
                            scrubPreviewMs - swipeStartPosMs);
                    return true;
                } else if (gestureMode == 2) {
                    float frac = clamp01(gestureStartFrac - dy / ph);
                    android.media.AudioManager am =
                            (android.media.AudioManager)
                            getSystemService(AUDIO_SERVICE);
                    int max = am.getStreamMaxVolume(
                            android.media.AudioManager.STREAM_MUSIC);
                    am.setStreamVolume(android.media.AudioManager
                            .STREAM_MUSIC, Math.round(frac * max), 0);
                    showSeekHint("🔊 " + barText(frac) + " "
                            + Math.round(frac * 100) + "%");
                    return true;
                } else if (gestureMode == 3) {
                    // Floor 10%: brightness gesture must never make
                    // the video look black (v1.8 floor was 1%).
                    float frac = Math.max(0.10f,
                            clamp01(gestureStartFrac - dy / ph));
                    WindowManager.LayoutParams lp =
                            getWindow().getAttributes();
                    lp.screenBrightness = frac;
                    getWindow().setAttributes(lp);
                    showSeekHint("☀️ " + barText(frac) + " "
                            + Math.round(frac * 100) + "%");
                    return true;
                } else if (gestureMode == 4) {
                    if (!fullscreen) {
                        playerWrap.setTranslationY(Math.max(0, dy * 0.6f));
                    }
                    return true;
                }
            } else if (e.getAction() == MotionEvent.ACTION_UP
                    || e.getAction() == MotionEvent.ACTION_CANCEL) {
                int mode = gestureMode;
                gestureMode = 0;
                if (mode == 1) {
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
                } else if (mode == 2 || mode == 3) {
                    uiHandler.postDelayed(
                            () -> seekHint.setVisibility(View.GONE), 600);
                    return true;
                } else if (mode == 4) {
                    playerWrap.setTranslationY(0);
                    if (e.getAction() == MotionEvent.ACTION_UP
                            && dy > dp(90)) {
                        if (fullscreen) toggleFullscreen();
                        else enterMiniPlayer();
                    }
                    return true;
                }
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
        gestureLp.bottomMargin = dp(52); // seek bar strip stays free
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
                dp(76), dp(76));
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
        spLp.setMargins(dp(6), 0, 0, 0);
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
        seekRow.setBackgroundColor(Color.TRANSPARENT);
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        seekRowLp.gravity = Gravity.BOTTOM;
        seekRowLp.bottomMargin = dp(2);
        playerWrap.addView(seekRow, seekRowLp);
        // v2.4: rotate at bottom-right corner of the video, above
        // the seek bar's end (seek row is 48dp + 2dp margin, so
        // 54dp bottom margin clears it — thumb never blocked).
        // Added after gesture layer + seek row: taps reach it.
        // 48dp touch target. Same corner portrait + fullscreen.
        FrameLayout.LayoutParams rotLp = new FrameLayout.LayoutParams(
                dp(48), dp(48));
        rotLp.gravity = Gravity.BOTTOM | Gravity.END;
        rotLp.setMargins(0, 0, dp(10), dp(54));
        playerWrap.addView(rotateBtn, rotLp);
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

        // v2.3 resume: reopening a half-watched video continues
        // from the exact saved position, with a start-over tap.
        long resumeAt = localUri == null
                ? Store.resumeMs(v.videoId) : 0;
        if (resumeAt > 10000) {
            statusText.setText("▶ যেখানে ছেড়েছিলেন ("
                    + Ui.humanDuration(resumeAt / 1000.0)
                    + ") সেখান থেকে চলছে");
            restartBtn = actionBtn("⏮ শুরু থেকে দেখুন");
            restartBtn.setOnClickListener(x -> {
                Store.setResumeMs(v.videoId, 0);
                if (controller != null) controller.seekTo(0);
                restartBtn.setVisibility(View.GONE);
                statusText.setText("⏮ শুরু থেকে চলছে");
            });
            LinearLayout.LayoutParams rlp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, dp(8), 0, 0);
            page.addView(restartBtn, rlp);
        }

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
        // 3D pop-in for action buttons (staggered, lightweight).
        if (!Store.dataSaver()) {
            for (int i = 0; i < actions.getChildCount(); i++) {
                android.view.View b = actions.getChildAt(i);
                b.setCameraDistance(8000 * getResources()
                        .getDisplayMetrics().density);
                b.setRotationX(35f);
                b.setScaleX(0.8f); b.setScaleY(0.8f);
                b.setAlpha(0f);
                b.animate().rotationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                        .setStartDelay(i * 60L).setDuration(300)
                        .setInterpolator(new android.view.animation
                                .OvershootInterpolator(1.6f)).start();
            }
        }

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
        Button b = Ui.btn(this, text, Color.argb(115, 0, 0, 0), Color.WHITE);
        b.setTextSize(11.5f);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        return b;
    }

    private View scrim(boolean top) {
        View v = new View(this);
        GradientDrawable g = new GradientDrawable(
                top ? GradientDrawable.Orientation.TOP_BOTTOM
                        : GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.argb(165, 0, 0, 0), Color.TRANSPARENT});
        v.setBackground(g);
        v.setClickable(false);
        v.setFocusable(false);
        return v;
    }

    /** Portrait: icon-only pills (no overlap). Fullscreen: full labels. */
    private void updateTopLabels() {
        if (lockBtn == null) return;
        lockBtn.setText(fullscreen ? "🔒 Lock" : "🔒");
        // Bottom-right corner icon only, like YouTube: expand in
        // portrait, shrink/exit in fullscreen.
        if (rotateBtn != null) {
            rotateBtn.setText(fullscreen ? "🗗" : "⛶");
        }
        pipBtn.setText(fullscreen ? "▣ Floating" : "▣");
        zoomBtn.setText(fullscreen
                ? (zoomed ? "⤡ Fit" : "⤢ Zoom")
                : (zoomed ? "⤡" : "⤢"));
    }

    private void toggleZoom() {
        zoomed = !zoomed;
        playerView.setResizeMode(zoomed
                ? AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                : AspectRatioFrameLayout.RESIZE_MODE_FIT);
        updateTopLabels();
        toast(zoomed ? "Zoom — screen ভরে গেছে" : "Fit — পুরো ভিডিও দেখা যাচ্ছে");
        setControlsVisible(true);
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
        // v2.6: old mini/PiP stream + prefetch stop competing
        // for bandwidth while this video starts.
        PlaybackService.stopForNewVideo();
        Yt.watchLoading = true;
        Yt.cancelPrefetch();
        playStartedAtMs = System.currentTimeMillis();
        blackFallbackDone = false;
        prevUri = null;
        prevAudio = null;
        prevLabel = null;
        spinner.setVisibility(View.VISIBLE);
        thumbOverlay.setVisibility(View.VISIBLE);
        statusText.setText("ভিডিও আনা হচ্ছে…");
        // Elapsed seconds: never a silent endless spinner.
        long startedAt = System.currentTimeMillis();
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (spinner.getVisibility() != View.VISIBLE) return;
                long sec = (System.currentTimeMillis() - startedAt) / 1000;
                statusText.setText(retryMsg.isEmpty()
                        ? "ভিডিও আনা হচ্ছে… " + sec + " সেকেন্ড"
                                + (sec >= 8 ? " — net ধীর হলে একটু সময় "
                                        + "লাগতে পারে" : "")
                        : retryMsg + " " + sec + " সেকেন্ড");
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
                        Yt.playStream(this, v.url(), audioOnlyMode,
                                msg -> retryMsg = msg);
                // Data saver: stream already starts 360p-first;
                // do NOT run a second qualities race before play
                // (that was a sequential delay before first frame).
                retryMsg = "";
                ui(() -> playStream(stream));
            } catch (Exception e) {
                String raw = String.valueOf(e.getMessage());
                retryMsg = "";
                ui(() -> {
                    Yt.watchLoading = false;
                    spinner.setVisibility(View.GONE);
                    statusText.setText(Errors.friendly(raw));
                    AlertDialog dlg = new AlertDialog.Builder(this)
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
                    // Diagnostics stay screenshot-able but small.
                    try {
                        android.widget.TextView mv = dlg.findViewById(
                                android.R.id.message);
                        if (mv != null) mv.setTextSize(11);
                    } catch (Exception ignored) {}
                });
            }
        });
    }

    private static float clamp01(float f) {
        return Math.max(0f, Math.min(1f, f));
    }

    private static String barText(float frac) {
        int filled = Math.round(frac * 10);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(i < filled ? "█" : "░");
        return b.toString();
    }

    /** Swipe down: shrink to mini player over Home, keep playing. */
    private void enterMiniPlayer() {
        if (controller == null || current == null) return;
        saveResume();
        PlaybackService.miniActive = true;
        PlaybackService.miniVideo = current;
        PlaybackService.miniAudioOnly = audioOnlyMode;
        Intent home = new Intent(this, MainActivity.class);
        home.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(home);
        finish();
    }

    private void playStream(Innertube.Stream stream) {
        playStreamAt(stream, -1);
    }

    private void playStreamAt(Innertube.Stream stream, long posMs) {
        if (stream.height > 0) {
            currentHeight = stream.height;
            chosenHeight = stream.height;
        }
        actualHeight = 0;
        Yt.Video v = current;
        PlaybackService.streamUri = stream.url;
        PlaybackService.audioUri = stream.audioUrl;
        PlaybackService.isHls = stream.isHls;
        PlaybackService.title = v.title;
        PlaybackService.artist = v.channel;
        PlaybackService.thumb = v.thumbnail;
        PlaybackService.startPositionMs = posMs >= 0 ? posMs
                : Store.resumeMs(v.videoId);
        PlaybackService.miniVideo = v;
        PlaybackService.miniAudioOnly = audioOnlyMode;
        PlaybackService.miniActive = false;
        Intent svc = new Intent(this, PlaybackService.class).setAction("LOAD");
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        connectController();
        beginLoad();
        statusText.setText(audioOnlyMode
                ? "🎵 Audio only — phone lock করলেও শোনা যাবে"
                : "🔒 Phone lock করলেও audio চলবে");
    }

    /** New stream loading: thumbnail + spinner stay until the first
     *  frame renders (STATE_READY alone hid the thumbnail and left
     *  a black screen when the video track could not decode). */
    private void beginLoad() {
        loadGen++;
        blackCheckExtended = false;
        if (!audioOnlyMode) thumbOverlay.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.VISIBLE);
        final int gen = loadGen;
        uiHandler.postDelayed(() -> checkBlack(gen), 4500);
    }

    private void checkBlack(int gen) {
        if (gen != loadGen || frameGen == gen || audioOnlyMode
                || localUri != null || controller == null) return;
        int state = controller.getPlaybackState();
        if (state == Player.STATE_BUFFERING) {
            // v2.6 ROOT CAUSE: at 42KB/s buffering lasts far
            // longer than the old 4.5s+4s windows, so slow
            // buffering was misread as a black screen, the
            // stream was restarted twice wasting bandwidth,
            // then it gave up ("ভিডিও আসছে না" screenshot).
            // Buffering is never black — keep waiting, show
            // the stage, recheck. Only READY+playing with no
            // frame is a true black/decode failure.
            statusText.setText("▶ চালু হচ্ছে… net ধীর, "
                    + "একটু অপেক্ষা করুন (buffer হচ্ছে)");
            uiHandler.postDelayed(() -> checkBlack(gen), 4000);
            return;
        }
        if (state != Player.STATE_READY) return;
        if (!controller.isPlaying()
                && controller.getCurrentPosition() <= 0) {
            // Ready but not started yet on slow net: nudge play
            // and recheck instead of restarting the stream.
            controller.play();
            uiHandler.postDelayed(() -> checkBlack(gen), 4000);
            return;
        }
        handleBlack();
    }

    /** Playing but no frame rendered = black screen. Revert to the
     *  previous quality if this was a switch, else fall back to
     *  progressive 360p (itag18, H.264) at the same position. */
    private void handleBlack() {
        if (blackFallbackDone) {
            spinner.setVisibility(View.GONE);
            thumbOverlay.setVisibility(View.VISIBLE);
            statusText.setText("ভিডিও আসছে না — আবার চেষ্টা করুন "
                    + "বা 🎵 Audio only চালান");
            return;
        }
        blackFallbackDone = true;
        long pos = controller != null
                ? controller.getCurrentPosition() : 0;
        // Recreate the surface first (stale surface = black).
        if (controller != null) {
            playerView.setPlayer(null);
            playerView.setPlayer(controller);
        }
        if (prevUri != null && !prevUri.isEmpty()
                && !prevUri.equals(PlaybackService.streamUri)) {
            statusText.setText("⚙ আগের quality-তে ফিরে যাচ্ছি…");
            if (prevLabel != null) {
                qualityLabel = prevLabel;
                qualityBtn.setText("⚙ " + prevLabel + " ▾");
            }
            PlaybackService.streamUri = prevUri;
            PlaybackService.audioUri = prevAudio;
            PlaybackService.startPositionMs = pos;
            Intent svc = new Intent(this, PlaybackService.class)
                    .setAction("LOAD");
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
            else startService(svc);
            connectController();
            beginLoad();
            return;
        }
        // Lowest progressive from the quality list (144p first
        // on slow net — v2.6, was fixed 360p).
        if (qualities != null) {
            Innertube.Quality lowest = null;
            for (Innertube.Quality q : qualities) {
                if ((q.audioUrl == null || q.audioUrl.isEmpty())
                        && !q.videoUrl.equals(
                                PlaybackService.streamUri)
                        && (lowest == null
                                || q.height < lowest.height)) {
                    lowest = q;
                }
            }
            if (lowest != null) {
                statusText.setText("ভিডিও আসছে না — "
                        + lowest.height + "p-তে আবার চেষ্টা হচ্ছে…");
                qualityLabel = lowest.label;
                qualityBtn.setText("⚙ " + lowest.label + " ▾");
                playQualityAt(lowest, pos);
                return;
            }
        }
        // Last resort: re-resolve the fast 360p-first stream.
        statusText.setText("ভিডিও আসছে না — 360p-তে আবার "
                + "চেষ্টা হচ্ছে…");
        Yt.Video v = current;
        bg.execute(() -> {
            try {
                Innertube.Stream stream =
                        Yt.playStream(this, v.url(), false, null);
                ui(() -> playStreamAt(stream, pos));
            } catch (Exception e) {
                ui(() -> {
                    spinner.setVisibility(View.GONE);
                    thumbOverlay.setVisibility(View.VISIBLE);
                    statusText.setText(Errors.friendly(
                            String.valueOf(e.getMessage())));
                });
            }
        });
    }

    /** Auto quality (v2.1): buffer-driven, steps UP to 720p
     *  quickly when net is healthy (559KB/s ~ 4.5Mbps carries
     *  720p), steps down only on real stall risk. Manual
     *  quality is NEVER overridden — monitor only reports
     *  chosen vs actual height + buffer for diagnostics. */
    private void netMonitor() {
        uiHandler.postDelayed(this::netMonitor, 4000);
        if (controller == null || localUri != null) return;
        // v2.3: save position every 4s (app kill loses at most
        // a few seconds) + sample real download speed so the
        // next video starts at a network-matched quality.
        saveResume();
        try {
            long rx = android.net.TrafficStats.getTotalRxBytes();
            long nowMs = System.currentTimeMillis();
            if (rx > 0 && lastRxBytes > 0 && nowMs > lastRxAt) {
                long kbps = (rx - lastRxBytes) * 8
                        / (nowMs - lastRxAt);
                if (kbps > 0 && controller.isPlaying()) {
                    Store.setMeasuredKbps((int) kbps);
                }
            }
            if (rx > 0) { lastRxBytes = rx; lastRxAt = nowMs; }
        } catch (Exception ignored) {}
        if (audioOnlyMode) return;
        int state = controller.getPlaybackState();
        if (state != Player.STATE_READY
                && state != Player.STATE_BUFFERING) return;
        long pos = controller.getCurrentPosition();
        long ahead = Math.max(0,
                controller.getBufferedPosition() - pos);
        long now = System.currentTimeMillis();
        // Diagnostics always visible: chosen vs ACTUAL height.
        if (actualHeight > 0) {
            statusText.setText("⚙ " + chosenHeight
                    + "p বাছা • চলছে " + actualHeight
                    + "p • buffer " + (ahead / 1000) + "s"
                    + (manualQuality ? " • manual" : " • Auto"));
        }
        if (manualQuality || qualities == null
                || qualities.isEmpty()) return;
        boolean stalling = state == Player.STATE_BUFFERING
                || ahead < 2500;
        if (stalling) { stallCount++; healthyCount = 0; }
        else if (ahead > 12000) { healthyCount++; stallCount = 0; }
        else { stallCount = 0; }
        if (stallCount >= 2 && now - lastStepAt >= 15000) {
            Innertube.Quality lower = null;
            for (Innertube.Quality q : qualities) {
                if (q.height < currentHeight && (lower == null
                        || q.height > lower.height)) lower = q;
            }
            stallCount = 0;
            lastStepAt = now;
            if (lower != null) {
                Store.setSlowNet(true);
                qualityLabel = "Auto " + lower.label;
                qualityBtn.setText("⚙ Auto " + lower.label + " ▾");
                statusText.setText("📶 Net কম — " + lower.label
                        + "-তে নামানো হচ্ছে যাতে ভিডিও চলে…");
                playQualityAt(lower, pos);
            } else if (!autoAudioDone) {
                autoAudioDone = true;
                Store.setSlowNet(true);
                audioOnlyMode = true;
                toast("Net খুব কম — 🎵 Audio only চলছে। "
                        + "ভিডিও চাইলে quality থেকে Auto চাপুন");
                statusText.setText("📶 Net খুব কম — 🎵 Audio only "
                        + "চলছে (ভিডিওর জন্য ⚙ Auto চাপুন)");
                startPlayback();
            }
        } else if (healthyCount >= 2 && currentHeight < 720
                && now - lastStepAt >= 8000) {
            // Step up: big buffer = jump straight toward 720p.
            int cap = ahead > 40000 ? 720
                    : ahead > 20000 ? 720 : 480;
            Innertube.Quality higher = null;
            for (Innertube.Quality q : qualities) {
                if (q.height > currentHeight && q.height <= cap
                        && (higher == null
                        || q.height > higher.height)) higher = q;
            }
            healthyCount = 0;
            if (higher != null) {
                lastStepAt = now;
                if (higher.height >= 360) Store.setSlowNet(false);
                qualityLabel = "Auto " + higher.label;
                qualityBtn.setText("⚙ Auto " + higher.label + " ▾");
                statusText.setText("📶 Net ভালো — " + higher.label
                        + "-তে ওঠানো হচ্ছে…");
                playQualityAt(higher, pos);
            }
        }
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
                    public void onVideoSizeChanged(
                            androidx.media3.common.VideoSize vs) {
                        if (vs.height > 0) {
                            actualHeight = vs.height;
                            statusText.setText("⚙ " + chosenHeight
                                    + "p বাছা • চলছে "
                                    + actualHeight + "p"
                                    + (manualQuality
                                            ? " • manual" : " • Auto"));
                        }
                    }

                    @Override
                    public void onRenderedFirstFrame() {
                        // Only NOW hide thumbnail/spinner — hiding on
                        // STATE_READY left a black screen when the
                        // video track could not decode (VP9/AV1).
                        frameGen = loadGen;
                        Yt.watchLoading = false;
                        loadDeferred();
                        spinner.setVisibility(View.GONE);
                        thumbOverlay.setVisibility(audioOnlyMode
                                ? View.VISIBLE : View.GONE);
                        // Small stage timing for his screenshot
                        // proof: tap->first-frame total + resolve.
                        long totalMs = playStartedAtMs > 0
                                ? System.currentTimeMillis()
                                        - playStartedAtMs : 0;
                        statusText.setText("▶ চালু হয়েছে "
                                + (totalMs / 1000.0) + "s"
                                + " • resolve "
                                + (Yt.lastStreamMs / 1000.0) + "s"
                                + (actualHeight > 0
                                        ? " • " + actualHeight + "p"
                                        : "")
                                + " • 🔒 lock করলেও চলবে");
                    }

                    @Override
                    public void onPlayerError(
                            androidx.media3.common.PlaybackException e) {
                        if (!audioOnlyMode && frameGen != loadGen) {
                            handleBlack();
                        } else {
                            statusText.setText(Errors.friendly(
                                    String.valueOf(e.getMessage())));
                        }
                    }

                    @Override
                    public void onPlaybackStateChanged(int state) {
                        if (state == Player.STATE_READY && audioOnlyMode) {
                            Yt.watchLoading = false;
                            loadDeferred();
                            spinner.setVisibility(View.GONE);
                            thumbOverlay.setVisibility(View.VISIBLE);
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
                && controller.getPlaybackState() == Player.STATE_READY
                && (audioOnlyMode || frameGen == loadGen)) {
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
                        // Closest real height at/below the network
                        // target — the height playback started at.
                        int target = Store.networkTargetHeight();
                        int autoH = 0;
                        for (Innertube.Quality q : qs) {
                            if (q.height <= target
                                    && q.height > autoH) {
                                autoH = q.height;
                            }
                        }
                        if (autoH == 0) {
                            autoH = qs.get(qs.size() - 1).height;
                        }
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
        labels[0] = "Auto (net অনুযায়ী " + Store.networkTargetHeight()
                + "p থেকে শুরু, net ভালো হলে 720p পর্যন্ত বাড়বে)";
        for (int i = 0; i < qualities.size(); i++) {
            Innertube.Quality q = qualities.get(i);
            String m = q.mime == null ? ""
                    : q.mime.toLowerCase(java.util.Locale.US);
            String codec = m.contains("avc1") ? " • H.264"
                    : m.contains("vp09") || m.contains("vp9")
                            || m.contains("webm") ? " • VP9"
                    : m.contains("av01") ? " • AV1" : "";
            // v2.2: list is already supported-only (Innertube
            // hides heights this phone cannot hardware-decode),
            // so no "নাও চলতে পারে" warning rows anymore.
            labels[i + 1] = q.label + codec
                    + (q.height == actualHeight ? " • চলছে" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("Quality বাছুন (এই phone-এ যা চলবে)")
                .setItems(labels, (d, which) -> {
                    if (which == 0) {
                        manualQuality = false;
                        autoAudioDone = false;
                        audioOnlyMode = false;
                        qualityLabel = "Auto";
                        qualityBtn.setText("⚙ Auto ▾");
                        Store.setSlowNet(false);
                        startPlayback();
                    } else {
                        Innertube.Quality q = qualities.get(which - 1);
                        String prev = qualityLabel;
                        manualQuality = true;
                        qualityLabel = q.label;
                        qualityBtn.setText("⚙ " + q.label + " ▾");
                        // Stale stream URL = failed switch reverting
                        // low. Re-resolve fresh if near expiry.
                        if (q.expiresAtMs > 0 && q.expiresAtMs
                                < System.currentTimeMillis() + 120000) {
                            statusText.setText("⚙ " + q.label
                                    + " fresh link আনা হচ্ছে…");
                            Yt.Video v = current;
                            bg.execute(() -> {
                                try {
                                    java.util.List<Innertube.Quality> qs =
                                            Innertube.qualities(
                                                    v.videoId);
                                    ui(() -> {
                                        qualities = qs;
                                        Innertube.Quality fresh = null;
                                        for (Innertube.Quality x : qs) {
                                            if (x.height == q.height) {
                                                fresh = x; break;
                                            }
                                        }
                                        playQuality(
                                                fresh != null ? fresh : q,
                                                prev);
                                    });
                                } catch (Exception e) {
                                    ui(() -> playQuality(q, prev));
                                }
                            });
                        } else {
                            playQuality(q, prev);
                        }
                    }
                })
                .show();
    }

    private void playQuality(Innertube.Quality q, String prev) {
        long pos = controller != null ? controller.getCurrentPosition()
                : Store.resumeMs(current.videoId);
        prevUri = PlaybackService.streamUri;
        prevAudio = PlaybackService.audioUri;
        prevLabel = prev;
        blackFallbackDone = false;
        playQualityAt(q, pos);
    }

    private void playQualityAt(Innertube.Quality q, long pos) {
        currentHeight = q.height;
        chosenHeight = q.height;
        actualHeight = 0;
        Yt.Video v = current;
        PlaybackService.streamUri = q.videoUrl;
        PlaybackService.audioUri = q.audioUrl;
        PlaybackService.isHls = false;
        PlaybackService.title = v.title;
        PlaybackService.artist = v.channel;
        PlaybackService.thumb = v.thumbnail;
        PlaybackService.startPositionMs = pos;
        Intent svc = new Intent(this, PlaybackService.class)
                .setAction("LOAD");
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        connectController();
        beginLoad();
        statusText.setText("⚙ " + q.label
                + " quality-তে বদলানো হচ্ছে…");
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
        b.setBackground(Ui.rounded(this, Color.argb(110, 0, 0, 0), 99));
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
        if (rotateBtn != null) rotateBtn.setVisibility(vis);
        if (topScrim != null) topScrim.setVisibility(vis);
        if (bottomScrim != null) bottomScrim.setVisibility(vis);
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
        uiHandler.postDelayed(hideControlsRunnable, 3000);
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
        if (controller.isPlaying()) {
            controller.pause();
            saveResume();
            setControlsVisible(true);
            cancelHideControls();
        } else {
            controller.play();
            scheduleHideControls();
        }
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
        if (fullscreen) {
            applyFullscreen(false);
            setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            applyFullscreen(true);
            setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
    }

    /** True fullscreen: video fills screen, bars hidden, scroll gone.
     *  Playback is untouched (same controller/position/quality). */
    private void applyFullscreen(boolean on) {
        fullscreen = on;
        if (on) {
            scrollView.setVisibility(View.GONE);
            playerWrap.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            applyImmersive(true);
        } else {
            applyImmersive(false);
            scrollView.setVisibility(View.VISIBLE);
            android.util.DisplayMetrics dm =
                    getResources().getDisplayMetrics();
            int portraitW = Math.min(dm.widthPixels, dm.heightPixels);
            playerWrap.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    portraitW * 9 / 16));
        }
        playerWrap.requestLayout();
        updateTopLabels();
        setControlsVisible(true);
    }

    private void applyImmersive(boolean on) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c =
                    getWindow().getInsetsController();
            if (c != null) {
                if (on) {
                    c.hide(android.view.WindowInsets.Type.statusBars()
                            | android.view.WindowInsets.Type.navigationBars());
                    c.setSystemBarsBehavior(
                            android.view.WindowInsetsController
                                    .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    c.show(android.view.WindowInsets.Type.statusBars()
                            | android.view.WindowInsets.Type.navigationBars());
                }
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    : View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
        if (on) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (inPip || playerWrap == null) return;
        // Physical rotate: landscape = fullscreen, portrait = watch page.
        if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
                && !fullscreen) {
            applyFullscreen(true);
        } else if (newConfig.orientation
                == Configuration.ORIENTATION_PORTRAIT && fullscreen) {
            applyFullscreen(false);
        } else if (fullscreen) {
            applyFullscreen(true);
        }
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
        if (controller != null && current != null
                && localUri == null
                && !current.videoId.isEmpty()) {
            long pos = controller.getCurrentPosition();
            long dur = controller.getDuration();
            if (dur > 0 && pos > dur - 10000) {
                Store.setResumeMs(current.videoId, 0, dur);
            } else {
                Store.setResumeMs(current.videoId, pos, dur);
            }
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
        saveResume();
        super.onBackPressed();
    }

    // ---------------- download ----------------
    /** v2.0: instant format sheet (144p-4K + audio), in-app
     *  multi-connection download to Gallery; 4K/MP3 honest handoff. */
    public static void download(Activity activity, Yt.Video video,
                                boolean audioOnly) {
        Dl.showSheet(activity, video, audioOnly);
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
                .setSmallIcon(R.drawable.ic_stat_mrtube)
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
                .setSmallIcon(ok ? R.drawable.ic_stat_mrtube
                        : android.R.drawable.stat_notify_error)
                .setContentTitle(ok ? "Download শেষ ✅" : "Download হয়নি")
                .setContentText(ok ? title + " — Downloads/MRTube-তে আছে"
                        : title + " — আবার চেষ্টা করুন")
                .setAutoCancel(true)
                .build());
    }
}
