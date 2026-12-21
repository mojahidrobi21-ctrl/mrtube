package com.mojahid.mrtube;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Channel page: tap a channel logo/name anywhere -> banner, real logo,
 * subscriber line, Subscribe (local follow), all videos list.
 */
public class ChannelActivity extends Activity {
    private static String channelId = "";
    private static String channelName = "";
    private static String avatarUrl = "";

    private final ExecutorService bg = Executors.newCachedThreadPool();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    public static void open(Context ctx, String id, String name,
                            String avatar) {
        if (id == null || id.isEmpty()) return;
        channelId = id;
        channelName = name == null ? "" : name;
        avatarUrl = avatar == null ? "" : avatar;
        ctx.startActivity(new Intent(ctx, ChannelActivity.class));
    }

    private int dp(int v) { return Ui.dp(this, v); }
    private void ui(Runnable r) { uiHandler.post(r); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Store.init(this);
        Ui.applyNight(Store.nightMode());

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout page = Ui.column(this);

        ImageView banner = new ImageView(this);
        banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
        banner.setBackgroundColor(Ui.CARD);
        int w = getResources().getDisplayMetrics().widthPixels;
        page.addView(banner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 6 / 16));

        LinearLayout head = Ui.column(this);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.setPadding(dp(16), dp(14), dp(16), dp(6));
        View logo = Ui.avatar(this, channelName, avatarUrl, 84);
        head.addView(logo);
        TextView nameView = Ui.tv(this, channelName, 20, Ui.TEXT, true);
        nameView.setGravity(Gravity.CENTER);
        nameView.setPadding(0, dp(10), 0, 0);
        head.addView(nameView);
        TextView metaView = Ui.tv(this, "channel-এর তথ্য আনা হচ্ছে…",
                12, Ui.MUTED, false);
        metaView.setGravity(Gravity.CENTER);
        metaView.setPadding(0, dp(4), 0, 0);
        head.addView(metaView);

        Yt.Video asVideo = new Yt.Video();
        asVideo.channelId = channelId;
        asVideo.channel = channelName;
        asVideo.avatarUrl = avatarUrl;
        Button subscribe = Ui.btn(this,
                Store.isSubscribed(channelId, channelName)
                        ? "🔔 Following" : "Subscribe",
                Ui.CHIP, Ui.TEXT);
        subscribe.setOnClickListener(x -> {
            boolean now = Store.toggleSubscribe(asVideo);
            subscribe.setText(now ? "🔔 Following" : "Subscribe");
        });
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.setMargins(0, dp(12), 0, 0);
        head.addView(subscribe, subLp);
        page.addView(head);

        TextView videosHead = Ui.tv(this, "সব ভিডিও", 16, Ui.TEXT, true);
        videosHead.setPadding(dp(16), dp(14), dp(16), dp(8));
        page.addView(videosHead);
        TextView status = Ui.tv(this, "ভিডিও আনা হচ্ছে…", 13, Ui.MUTED,
                false);
        status.setPadding(dp(16), 0, dp(16), dp(8));
        page.addView(status);
        LinearLayout box = Ui.column(this);
        page.addView(box);

        scroll.addView(page);
        setContentView(scroll);

        bg.execute(() -> {
            try {
                Innertube.ChannelInfo info =
                        Innertube.channelInfo(channelId);
                ui(() -> {
                    if (!info.name.isEmpty()) nameView.setText(info.name);
                    metaView.setText(info.meta.isEmpty()
                            ? "" : info.meta);
                    if (!info.bannerUrl.isEmpty()) {
                        Img.load(this, info.bannerUrl, banner);
                    }
                });
            } catch (Exception e) {
                ui(() -> metaView.setText(""));
            }
        });
        bg.execute(() -> {
            List<Yt.Video> videos =
                    Yt.channelLatest(channelId, channelName, 25);
            ui(() -> {
                status.setText(videos.isEmpty()
                        ? "ভিডিও আনা যায়নি — net check করে আবার আসুন।"
                        : "");
                MainActivity cards = new MainActivity();
                for (Yt.Video v : videos) {
                    if (v.avatarUrl.isEmpty()) v.avatarUrl = avatarUrl;
                    box.addView(cards.videoCardFor(this, v));
                }
                Yt.prefetchStreams(videos, 6);
            });
        });
    }
}
