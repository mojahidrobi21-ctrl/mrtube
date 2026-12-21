package com.mojahid.mrtube;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.media3.ui.PlayerView;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shorts: vertical full-screen feed, swipe up = next, swipe down =
 * previous, autoplay, like/share/download on the side. Tap = pause.
 */
public class ShortsActivity extends Activity {
    private final ExecutorService bg = Executors.newCachedThreadPool();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final List<Yt.Video> items = new ArrayList<>();
    private int index = 0;
    private PlayerView playerView;
    private ImageView thumb;
    private ProgressBar spinner;
    private TextView titleView;
    private TextView channelView;
    private TextView statusView;
    private Button likeBtn;
    private MediaController controller;
    private ListenableFuture<MediaController> controllerFuture;
    private float downY = 0;
    private int playSeq = 0;

    public static void open(Context ctx) {
        ctx.startActivity(new Intent(ctx, ShortsActivity.class));
    }

    private int dp(int v) { return Ui.dp(this, v); }
    private void ui(Runnable r) { uiHandler.post(r); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Store.init(this);
        Ui.applyNight(Store.nightMode());

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        playerView = new PlayerView(this);
        playerView.setUseController(false);
        root.addView(playerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setClickable(false);
        root.addView(thumb, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        spinner = new ProgressBar(this);
        FrameLayout.LayoutParams spinLp = new FrameLayout.LayoutParams(
                dp(52), dp(52));
        spinLp.gravity = Gravity.CENTER;
        root.addView(spinner, spinLp);

        // Swipe layer: up = next, down = previous, tap = pause/play.
        View swipe = new View(this);
        swipe.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                downY = e.getY();
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_UP) {
                float dy = e.getY() - downY;
                if (dy < -dp(70)) playAt(index + 1);
                else if (dy > dp(70)) playAt(index - 1);
                else if (controller != null) {
                    if (controller.isPlaying()) controller.pause();
                    else controller.play();
                }
                return true;
            }
            return true;
        });
        root.addView(swipe, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView head = Ui.tv(this, "▶ Shorts", 19, Ui.TEXT, true);
        FrameLayout.LayoutParams headLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        headLp.setMargins(dp(16), dp(14), 0, 0);
        root.addView(head, headLp);
        statusView = Ui.tv(this, "Shorts আনা হচ্ছে…", 13, Ui.MUTED, false);
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        stLp.setMargins(0, dp(52), 0, 0);
        root.addView(statusView, stLp);

        // Bottom-left title + channel.
        LinearLayout meta = Ui.column(this);
        channelView = Ui.tv(this, "", 14, Ui.TEXT, true);
        titleView = Ui.tv(this, "", 14, Ui.TEXT, false);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(channelView);
        meta.addView(titleView);
        meta.addView(Ui.tv(this, "উপরে টানুন = পরের Shorts • নিচে টানুন = আগেরটা",
                11, Ui.MUTED, false));
        FrameLayout.LayoutParams metaLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.gravity = Gravity.BOTTOM;
        metaLp.setMargins(dp(16), 0, dp(92), dp(22));
        root.addView(meta, metaLp);

        // Right side actions.
        LinearLayout actions = Ui.column(this);
        actions.setGravity(Gravity.CENTER_HORIZONTAL);
        likeBtn = sideBtn("👍");
        likeBtn.setOnClickListener(x -> {
            if (items.isEmpty()) return;
            boolean liked = Store.toggleLike(items.get(index).videoId);
            likeBtn.setText(liked ? "❤️" : "👍");
        });
        actions.addView(likeBtn);
        Button share = sideBtn("↗");
        share.setOnClickListener(x -> {
            if (items.isEmpty()) return;
            Yt.Video v = items.get(index);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, v.title + "\n" + v.url());
            startActivity(Intent.createChooser(send, "Share করুন"));
        });
        actions.addView(share);
        Button dl = sideBtn("↓");
        dl.setOnClickListener(x -> {
            if (!items.isEmpty()) {
                WatchActivity.download(this, items.get(index), false);
            }
        });
        actions.addView(dl);
        FrameLayout.LayoutParams actLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.gravity = Gravity.BOTTOM | Gravity.END;
        actLp.setMargins(0, 0, dp(12), dp(90));
        root.addView(actions, actLp);

        setContentView(root);
        loadShorts();
    }

    private Button sideBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(20);
        b.setTextColor(Ui.TEXT);
        b.setBackground(Ui.rounded(this, Color.argb(140, 0, 0, 0), 99));
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(56), dp(56));
        lp.setMargins(0, dp(10), 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void loadShorts() {
        bg.execute(() -> {
            try {
                List<Yt.Video> out = new ArrayList<>();
                for (Innertube.Item it : Innertube.shorts(20)) {
                    out.add(Yt.fromItem(it));
                }
                ui(() -> {
                    items.clear();
                    items.addAll(out);
                    statusView.setText("");
                    Yt.prefetchStreams(items, 4);
                    playAt(0);
                });
            } catch (Exception e) {
                ui(() -> {
                    spinner.setVisibility(View.GONE);
                    statusView.setText("Shorts আনা যায়নি — net check করে "
                            + "আবার আসুন।");
                });
            }
        });
    }

    private void playAt(int i) {
        if (items.isEmpty()) return;
        index = Math.max(0, Math.min(i, items.size() - 1));
        Yt.Video v = items.get(index);
        final int seq = ++playSeq;
        titleView.setText(v.title);
        channelView.setText(v.channel);
        likeBtn.setText(Store.isLiked(v.videoId) ? "❤️" : "👍");
        thumb.setVisibility(View.VISIBLE);
        Img.load(this, v.thumbnail, thumb);
        spinner.setVisibility(View.VISIBLE);
        Store.addHistory(v);
        bg.execute(() -> {
            try {
                Innertube.Stream stream =
                        Yt.playStream(this, v.url(), false);
                ui(() -> {
                    if (seq != playSeq) return;
                    PlaybackService.streamUri = stream.url;
                    PlaybackService.audioUri = stream.audioUrl;
                    PlaybackService.isHls = stream.isHls;
                    PlaybackService.title = v.title;
                    PlaybackService.artist = v.channel;
                    PlaybackService.thumb = v.thumbnail;
                    PlaybackService.startPositionMs = 0;
                    Intent svc = new Intent(this, PlaybackService.class)
                            .setAction("LOAD");
                    if (Build.VERSION.SDK_INT >= 26) {
                        startForegroundService(svc);
                    } else startService(svc);
                    connectController();
                });
            } catch (Exception e) {
                ui(() -> {
                    if (seq != playSeq) return;
                    spinner.setVisibility(View.GONE);
                    Toast.makeText(this,
                            "এই Shorts-টা চলল না — উপরে টেনে পরেরটা দেখুন।",
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void connectController() {
        if (controller != null) {
            playerView.setPlayer(controller);
            controller.setRepeatMode(Player.REPEAT_MODE_ONE);
            hideThumbWhenReady();
            return;
        }
        SessionToken token = new SessionToken(this,
                new ComponentName(this, PlaybackService.class));
        controllerFuture = new MediaController.Builder(this, token)
                .buildAsync();
        controllerFuture.addListener(() -> {
            try {
                controller = controllerFuture.get();
                playerView.setPlayer(controller);
                controller.setRepeatMode(Player.REPEAT_MODE_ONE);
                hideThumbWhenReady();
                controller.addListener(new Player.Listener() {
                    @Override
                    public void onPlaybackStateChanged(int state) {
                        if (state == Player.STATE_READY) {
                            spinner.setVisibility(View.GONE);
                            thumb.setVisibility(View.GONE);
                        }
                    }
                });
            } catch (Exception ignored) {}
        }, MoreExecutors.directExecutor());
    }

    private void hideThumbWhenReady() {
        if (controller != null
                && controller.getPlaybackState() == Player.STATE_READY) {
            spinner.setVisibility(View.GONE);
            thumb.setVisibility(View.GONE);
        }
    }

    @Override
    protected void onDestroy() {
        if (controller != null) {
            controller.setRepeatMode(Player.REPEAT_MODE_OFF);
        }
        if (controllerFuture != null) {
            MediaController.releaseFuture(controllerFuture);
        }
        super.onDestroy();
    }
}
