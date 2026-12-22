package com.mojahid.mrtube;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.media3.ui.PlayerView;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MRTube home: YouTube-app-style dark feed, instant cached search,
 * tap = play. Tabs: Home / Shorts / Library / আমি.
 */
public class MainActivity extends Activity {
    private final ExecutorService bg = Executors.newCachedThreadPool();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private FrameLayout pageHost;
    private LinearLayout topSection;
    private Button musicBtn;
    private String tab = "home";
    private final Map<String, View> navButtons = new HashMap<>();

    // feed/search state
    private LinearLayout feedBox;
    private TextView statusText;
    private EditText searchInput;
    private boolean suppressWatcher = false;
    private int searchSeq = 0;
    private boolean hasResults = false;
    private String activeChip = "সব";
    private String currentQuery = "";
    private String currentParams = "";
    private boolean musicMode = false;
    private final Map<String, Button> chipButtons = new HashMap<>();
    private Runnable pendingSearch;
    private LinearLayout suggestBox;
    private LinearLayout miniBar;
    private PlayerView miniPlayerView;
    private TextView miniTitle;
    private Button miniPlayBtn;
    private MediaController miniController;
    private int suggestSeq = 0;

    private static final String[][] CATS = {
            {"সব", Yt.FEED_QUERY},
            {"গান", "বাংলা গান"},
            {"ওয়াজ", "বাংলা ওয়াজ"},
            {"খবর", "বাংলাদেশ খবর আজ"},
            {"সিনেমা", "বাংলা সিনেমা"},
            {"খেলা", "ক্রিকেট খেলা"},
            {"আজকের", Yt.FEED_QUERY},
            {"সবচেয়ে বেশি দেখা", Yt.FEED_QUERY},
    };

    private static String chipParams(String chip) {
        if ("আজকের".equals(chip)) return "EgIIAg==";
        if ("সবচেয়ে বেশি দেখা".equals(chip)) return "CAMSAhAB";
        return "";
    }

    private int dp(int v) { return Ui.dp(this, v); }
    private TextView tv(String s, float sp, int color, boolean bold) {
        return Ui.tv(this, s, sp, color, bold);
    }
    private LinearLayout column() { return Ui.column(this); }
    private void ui(Runnable r) { uiHandler.post(r); }
    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Store.init(this);
        // v2.2: know real hardware codec support from the start,
        // so only supported formats/qualities are ever offered.
        Innertube.setCodecSupport(this);
        Ui.applyNight(Store.nightMode());
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }

        // v1.6: RelativeLayout root, NO nested LinearLayout weights.
        // v1.4/v1.5 nested column+weight+FrameLayout rendered on
        // Mojahid's phone as header alone, vertically centred, with
        // search/chips/feed missing (screenshots 2026-12-21 17:44
        // and 18:22) even though the code read correct. So the top
        // bar/search/chips are now direct root children pinned to
        // the top, pageHost is BELOW them and ABOVE the bottom nav,
        // nav pinned to the bottom. Nothing can float to the middle.
        RelativeLayout root = new RelativeLayout(this);
        root.setBackgroundColor(Ui.BG);
        View nav = bottomNav();
        nav.setId(View.generateViewId());
        RelativeLayout.LayoutParams navLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        root.addView(nav, navLp);
        topSection = buildTopSection();
        topSection.setId(View.generateViewId());
        RelativeLayout.LayoutParams topLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        root.addView(topSection, topLp);
        pageHost = new FrameLayout(this);
        RelativeLayout.LayoutParams hostLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        hostLp.addRule(RelativeLayout.BELOW, topSection.getId());
        hostLp.addRule(RelativeLayout.ABOVE, nav.getId());
        root.addView(pageHost, hostLp);
        miniBar = buildMiniBar();
        miniBar.setId(View.generateViewId());
        RelativeLayout.LayoutParams miniLp =
                new RelativeLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        miniLp.addRule(RelativeLayout.ABOVE, nav.getId());
        miniLp.setMargins(dp(8), 0, dp(8), dp(6));
        root.addView(miniBar, miniLp);
        setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        showTab("home");
        autoUpdateCheck();
        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    /** YouTube/other app Share -> MRTube: open the video directly. */
    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null && intent.getData() != null) {
            text = intent.getData().toString();
        }
        if (text == null) return;
        String vid = Innertube.videoIdOf(text);
        if (vid.isEmpty()) return;
        Yt.Video v = new Yt.Video();
        v.videoId = vid;
        v.title = "ভিডিও";
        v.thumbnail = YtFormat.smallThumb(vid, "");
        WatchActivity.open(this, v, false);
    }

    /** YouTube-style mini player bar above bottom nav. */
    private LinearLayout buildMiniBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Ui.rounded(this, Color.parseColor("#1f1f1f"), 12));
        bar.setPadding(dp(6), dp(6), dp(6), dp(6));
        bar.setVisibility(View.GONE);
        miniPlayerView = new PlayerView(this);
        miniPlayerView.setUseController(false);
        bar.addView(miniPlayerView, new LinearLayout.LayoutParams(
                dp(112), dp(63)));
        miniTitle = tv("", 13, Ui.TEXT, true);
        miniTitle.setMaxLines(2);
        miniTitle.setEllipsize(TextUtils.TruncateAt.END);
        miniTitle.setPadding(dp(10), 0, dp(6), 0);
        bar.addView(miniTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        miniPlayBtn = Ui.btn(this, "⏸", Ui.CHIP, Ui.TEXT);
        miniPlayBtn.setOnClickListener(x -> {
            if (miniController == null) return;
            if (miniController.isPlaying()) {
                miniController.pause();
                if (PlaybackService.miniVideo != null) {
                    Store.setResumeMs(
                            PlaybackService.miniVideo.videoId,
                            miniController.getCurrentPosition(),
                            miniController.getDuration());
                }
            } else miniController.play();
            miniPlayBtn.setText(miniController.isPlaying() ? "⏸" : "▶");
        });
        bar.addView(miniPlayBtn);
        Button close = Ui.btn(this, "✕", Ui.CHIP, Ui.TEXT);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(dp(6), 0, 0, 0);
        close.setOnClickListener(x -> {
            // v2.3: closing mini player saves exact position —
            // reopening from History resumes right there.
            if (miniController != null
                    && PlaybackService.miniVideo != null) {
                long pos = miniController.getCurrentPosition();
                long dur = miniController.getDuration();
                if (dur > 0 && pos > dur - 10000) {
                    Store.setResumeMs(
                            PlaybackService.miniVideo.videoId, 0, dur);
                } else {
                    Store.setResumeMs(
                            PlaybackService.miniVideo.videoId, pos, dur);
                }
            }
            PlaybackService.miniActive = false;
            if (miniController != null) miniController.stop();
            stopService(new Intent(this, PlaybackService.class));
            miniBar.setVisibility(View.GONE);
        });
        bar.addView(close, clp);
        bar.setOnClickListener(x -> {
            if (PlaybackService.miniVideo == null) return;
            PlaybackService.miniActive = false;
            miniBar.setVisibility(View.GONE);
            WatchActivity.openResume(this, PlaybackService.miniVideo,
                    PlaybackService.miniAudioOnly);
        });
        return bar;
    }

    private void refreshMiniPlayer() {
        if (miniBar == null) return;
        if (!PlaybackService.miniActive
                || PlaybackService.miniVideo == null) {
            miniBar.setVisibility(View.GONE);
            return;
        }
        miniTitle.setText(PlaybackService.miniVideo.title);
        miniBar.setVisibility(View.VISIBLE);
        if (miniController != null) {
            miniPlayerView.setPlayer(miniController);
            miniPlayBtn.setText(miniController.isPlaying() ? "⏸" : "▶");
            return;
        }
        SessionToken token = new SessionToken(this,
                new android.content.ComponentName(this,
                        PlaybackService.class));
        ListenableFuture<MediaController> fut =
                new MediaController.Builder(this, token).buildAsync();
        fut.addListener(() -> {
            try {
                miniController = fut.get();
                miniPlayerView.setPlayer(miniController);
                miniPlayBtn.setText(
                        miniController.isPlaying() ? "⏸" : "▶");
                miniController.addListener(new Player.Listener() {
                    @Override public void onIsPlayingChanged(
                            boolean isPlaying) {
                        miniPlayBtn.setText(isPlaying ? "⏸" : "▶");
                    }
                });
            } catch (Exception ignored) {}
        }, MoreExecutors.directExecutor());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMiniPlayer();
        // Library/history may have changed in WatchActivity.
        if ("library".equals(tab) || "me".equals(tab) || "subs".equals(tab)) showTab(tab);
    }

    // ---------------- bottom nav ----------------
    private View bottomNav() {
        // v2.6 (Mojahid screenshot): YouTube-style bottom bar —
        // Home, Shorts, +, subscriptions bell, profile avatar.
        // Library stays reachable from the profile page
        // (Library chips + Downloads row + History >).
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setBackgroundColor(Color.BLACK);
        nav.setPadding(dp(6), dp(6), dp(6), dp(10));
        String[][] tabs = {
                {"home", "\u2302\nHome"}, {"shorts", "\u25b6\nShorts"},
                {"plus", "\u2295"}, {"subs", "\ud83d\udd14\n\u09b8\u09be\u09ac\u09b8\u09cd\u0995\u09cd\u09b0\u09bf\u09aa\u09b6\u09a8"}};
        for (String[] t : tabs) {
            Button b = new Button(this);
            b.setText(t[1]);
            b.setTextSize("plus".equals(t[0]) ? 26 : 10);
            b.setAllCaps(false);
            b.setBackgroundColor(Color.TRANSPARENT);
            b.setPadding(dp(2), dp(4), dp(2), dp(4));
            if ("plus".equals(t[0])) {
                b.setOnClickListener(v -> {
                    showTab("home");
                    if (searchInput != null) searchInput.requestFocus();
                    toast("\u09ad\u09bf\u09a1\u09bf\u0993\u09b0 \u09a8\u09be\u09ae \u09ac\u09be link \u09b2\u09bf\u0996\u09c1\u09a8");
                });
            } else {
                b.setOnClickListener(v -> showTab(t[0]));
            }
            nav.addView(b, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            navButtons.put(t[0], b);
        }
        ImageView avatar = profilePhotoView(34);
        avatar.setContentDescription("\u0986\u09ae\u09bf");
        avatar.setOnClickListener(v -> showTab("me"));
        LinearLayout avatarBox = new LinearLayout(this);
        avatarBox.setGravity(Gravity.CENTER);
        avatarBox.addView(avatar);
        nav.addView(avatarBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        navButtons.put("me", avatarBox);
        return nav;
    }

    /** Round profile photo (his real photo, bundled). */
    private ImageView profilePhotoView(int sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.profile_photo);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setLayoutParams(new LinearLayout.LayoutParams(
                dp(sizeDp), dp(sizeDp)));
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view,
                                   android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(),
                        view.getHeight());
            }
        });
        return iv;
    }

    private void showTab(String which) {
        if ("shorts".equals(which)) {
            // Shorts is its own full-screen activity; Home stays
            // underneath so Back returns to the feed, not a blank page.
            ShortsActivity.open(this);
            which = "home";
            if ("home".equals(tab) && pageHost.getChildCount() > 0) return;
        }
        tab = which;
        for (Map.Entry<String, View> e : navButtons.entrySet()) {
            boolean sel = e.getKey().equals(which);
            if (e.getValue() instanceof Button) {
                ((Button) e.getValue()).setTextColor(
                        sel ? Ui.TEXT : Ui.MUTED);
                e.getValue().setBackground(sel
                        ? Ui.rounded(this, Ui.CHIP, 99) : null);
            } else {
                e.getValue().setBackground(sel
                        ? Ui.rounded(this, Ui.CHIP, 99) : null);
            }
        }
        if (topSection != null) {
            topSection.setVisibility("home".equals(which)
                    ? View.VISIBLE : View.GONE);
        }
        // Bottom nav selected pop (3D-ish bounce, lightweight).
        View selBtn = navButtons.get(which);
        if (selBtn != null && !Store.dataSaver()) {
            selBtn.setScaleX(0.82f); selBtn.setScaleY(0.82f);
            selBtn.animate().scaleX(1f).scaleY(1f).setDuration(280)
                    .setInterpolator(new android.view.animation
                            .OvershootInterpolator(2.2f)).start();
        }
        pageHost.removeAllViews();
        FrameLayout.LayoutParams full = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        full.gravity = Gravity.TOP | Gravity.START;
        switch (which) {
            case "subs": pageHost.addView(subsPage(), full); break;
            case "library": pageHost.addView(libraryPage(), full); break;
            case "me": pageHost.addView(mePage(), full); break;
            default: {
                ScrollView scroll = new ScrollView(this);
                scroll.setFillViewport(true);
                scroll.setBackgroundColor(Ui.BG);
                feedBox = column();
                feedBox.setGravity(Gravity.TOP);
                scroll.addView(feedBox, new ScrollView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                pageHost.addView(scroll, full);
                hasResults = false;
                // Skeleton cards visible immediately, even offline.
                renderSkeleton();
                if (statusText != null) {
                    statusText.setText("ভিডিও আনা হচ্ছে…");
                }
                feedRotation++;
                loadFeed(feedQueryFor(activeChip),
                        chipParams(activeChip), true);
                break;
            }
        }
        animatePageIn();
    }

    /** 3D cube/flip section transition (~300ms, no jank). */
    private void animatePageIn() {
        if (Store.dataSaver() || pageHost.getChildCount() == 0) return;
        View page = pageHost.getChildAt(0);
        float density = getResources().getDisplayMetrics().density;
        page.setCameraDistance(9000 * density);
        page.setPivotX(0f);
        page.setRotationY(-14f);
        page.setScaleX(0.96f); page.setScaleY(0.96f);
        page.setAlpha(0f);
        page.animate().rotationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(320)
                .setInterpolator(new android.view.animation
                        .DecelerateInterpolator()).start();
    }

    // ---------------- feed / search page ----------------
    /** Header + search + chips, direct child of the root, pinned top. */
    private LinearLayout buildTopSection() {
        LinearLayout page = column();
        page.setBackgroundColor(Ui.BG);
        page.setGravity(Gravity.TOP | Gravity.START);

        // Top bar, YouTube-Premium-app style: red play mark in the
        // top-left corner + MRTube bold + Premium under it.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(10), dp(14), dp(4));
        TextView logo = tv("M▶", 15, Color.WHITE, true);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(Ui.rounded(this,
                Color.parseColor("#e60000"), 9));
        header.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(30)));
        LinearLayout names = column();
        names.setPadding(dp(8), 0, 0, 0);
        names.addView(tv("MRTube", 19, Ui.TEXT, true));
        TextView premium = tv("P R E M I U M  •  v2.7", 10,
                Color.parseColor("#ff3333"), true);
        names.addView(premium);
        header.addView(names);
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        musicBtn = Ui.btn(this, musicMode ? "🎵 গান ON" : "🎵 গান",
                musicMode ? Ui.GREEN : Ui.CHIP,
                musicMode ? Color.parseColor("#052e16") : Ui.TEXT);
        musicBtn.setTextSize(13);
        musicBtn.setOnClickListener(x -> {
            musicMode = !musicMode;
            toast(musicMode
                    ? "🎵 গান mode ON — ভিডিওতে tap করলে শুধু গান চলবে, "
                            + "phone lock করলেও শোনা যাবে"
                    : "🎵 গান mode OFF");
            musicBtn.setText(musicMode ? "🎵 গান ON" : "🎵 গান");
            musicBtn.setBackground(Ui.rounded(this,
                    musicMode ? Ui.GREEN : Ui.CHIP, 99));
            musicBtn.setTextColor(musicMode
                    ? Color.parseColor("#052e16") : Ui.TEXT);
        });
        Button refreshBtn = Ui.btn(this, "⟳ নতুন", Ui.CHIP, Ui.TEXT);
        refreshBtn.setTextSize(13);
        refreshBtn.setOnClickListener(x -> {
            // Fresh feed now: next rotating query, seen pushed down.
            feedRotation++;
            toast("⟳ নতুন ভিডিও আনা হচ্ছে…");
            loadFeed(feedQueryFor(activeChip), chipParams(activeChip),
                    true);
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, dp(8), 0);
        header.addView(refreshBtn, rlp);
        header.addView(musicBtn);
        page.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));

        // Search box (instant: debounce + cache, old results stay)
        searchInput = new EditText(this);
        searchInput.setHint("🔎 ভিডিও খুঁজুন…");
        searchInput.setHintTextColor(Color.parseColor("#bbbbbb"));
        searchInput.setTextColor(Ui.TEXT);
        searchInput.setTextSize(15);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setBackground(Ui.rounded(this,
                Color.parseColor("#2b2b2b"), 99));
        searchInput.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        searchLp.setMargins(dp(14), dp(6), dp(14), dp(4));
        page.addView(searchInput, searchLp);
        suggestBox = column();
        suggestBox.setBackgroundColor(Ui.BG);
        suggestBox.setVisibility(View.GONE);
        page.addView(suggestBox);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (suppressWatcher) return;
                String q = s.toString().trim();
                if (pendingSearch != null) uiHandler.removeCallbacks(pendingSearch);
                // YouTube-style: suggestions appear while typing.
                pendingSearch = () -> loadSuggestions(q);
                uiHandler.postDelayed(pendingSearch, 150);
            }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            String q = searchInput.getText().toString().trim();
            if (!q.isEmpty()) {
                hideSuggestions();
                Store.addRecentSearch(q);
                loadFeed(q);
            }
            return true;
        });
        searchInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                loadSuggestions(searchInput.getText().toString().trim());
            }
        });

        {
            HorizontalScrollView chipScroll = new HorizontalScrollView(this);
            chipScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout chipRow = new LinearLayout(this);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            chipRow.setPadding(dp(12), dp(6), dp(12), dp(8));
            chipButtons.clear();
            for (String[] cat : CATS) {
                Button chip = Ui.btn(this, cat[0], Ui.CHIP, Ui.TEXT);
                chip.setTextSize(13);
                chip.setSingleLine(true);
                chip.setOnClickListener(v -> {
                    activeChip = cat[0];
                    hideSuggestions();
                    refreshChips();
                    feedRotation++;
                    loadFeed(feedQueryFor(cat[0]),
                            chipParams(cat[0]), true);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, dp(8), 0);
                chipRow.addView(chip, lp);
                chipButtons.put(cat[0], chip);
            }
            chipScroll.addView(chipRow);
            page.addView(chipScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
            refreshChips();
        }

        statusText = tv("ভিডিও আনা হচ্ছে…", 13,
                Color.parseColor("#cccccc"), false);
        statusText.setPadding(dp(16), dp(2), dp(16), dp(6));
        page.addView(statusText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return page;
    }

    private String chipQuery(String chip) {
        for (String[] cat : CATS) if (cat[0].equals(chip)) return cat[1];
        return Yt.FEED_QUERY;
    }

    // v2.7 FRESH FEED: one fixed query + 24h cache showed the
    // same old videos every open (Mojahid 2026-12-22). Each
    // open/refresh rotates to a different freshness query, and
    // already-seen (history) videos are pushed to the bottom.
    private int feedRotation = (int) (System.currentTimeMillis()
            / 60000L) % 997;
    private boolean feedLoad = false;

    private String feedQueryFor(String chip) {
        String[] pool;
        switch (chip) {
            case "গান": pool = new String[]{
                    "বাংলা নতুন গান আজ", "বাংলা গান ২০২৬ নতুন",
                    "বাংলা হিট গান আজকের", "নতুন বাংলা গান ভাইরাল"};
                break;
            case "ওয়াজ": pool = new String[]{
                    "বাংলা নতুন ওয়াজ আজ", "ওয়াজ মাহফিল নতুন ২০২৬",
                    "বাংলা ওয়াজ আজকের", "নতুন ওয়াজ ভাইরাল"};
                break;
            case "খবর": pool = new String[]{
                    "বাংলাদেশ খবর আজ", "আজকের বাংলাদেশ সংবাদ",
                    "বাংলাদেশ ব্রেকিং নিউজ আজ", "ঢাকা খবর আজকের"};
                break;
            case "সিনেমা": pool = new String[]{
                    "বাংলা নতুন সিনেমা", "বাংলা নাটক নতুন আজ",
                    "বাংলা সিনেমা ২০২৬", "নতুন বাংলা নাটক ভাইরাল"};
                break;
            case "খেলা": pool = new String[]{
                    "ক্রিকেট খেলা আজ", "বাংলাদেশ ক্রিকেট আজকের",
                    "ক্রিকেট হাইলাইটস নতুন", "ফুটবল খেলা আজ"};
                break;
            default: pool = new String[]{
                    "বাংলাদেশ আজকের জনপ্রিয় ভিডিও",
                    "বাংলা নতুন ভিডিও আজ",
                    "বাংলাদেশ trending আজ",
                    "বাংলা ভাইরাল ভিডিও নতুন",
                    "বাংলা নাটক নতুন আজ",
                    "বাংলাদেশ খবর আজ নতুন"};
        }
        return pool[Math.abs(feedRotation) % pool.length];
    }

    /** Seen (history) videos go last; unseen rotate by seed so
     *  the top is not the same old list every open. */
    private List<Yt.Video> freshOrder(List<Yt.Video> in) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Yt.Video h : Store.history()) seen.add(h.videoId);
        List<Yt.Video> fresh = new java.util.ArrayList<>();
        List<Yt.Video> old = new java.util.ArrayList<>();
        java.util.Set<String> dup = new java.util.HashSet<>();
        for (Yt.Video v : in) {
            if (!dup.add(v.videoId)) continue;
            (seen.contains(v.videoId) ? old : fresh).add(v);
        }
        if (fresh.size() > 3) {
            int shift = Math.abs(feedRotation) % fresh.size();
            java.util.Collections.rotate(fresh, -shift);
        }
        fresh.addAll(old);
        return fresh;
    }

    private void refreshChips() {
        for (Map.Entry<String, Button> e : chipButtons.entrySet()) {
            boolean sel = e.getKey().equals(activeChip);
            e.getValue().setBackground(
                    Ui.rounded(this, sel ? Color.WHITE
                            : Color.parseColor("#2b2b2b"), 99));
            e.getValue().setTextColor(sel ? Color.BLACK : Ui.TEXT);
        }
    }

    /** Instant: cached results render now, fresh replace when they arrive. */
    private void loadFeed(String query) { loadFeed(query, "", false); }

    private void loadFeed(String query, String params) {
        loadFeed(query, params, false);
    }

    private void loadFeed(String query, String params, boolean isFeed) {
        feedLoad = isFeed;
        currentQuery = query;
        currentParams = params;
        final int seq = ++searchSeq;
        Yt.cancelSearch();
        List<Yt.Video> cached = Yt.cachedSearch(this, query, params);
        if (cached != null && !cached.isEmpty()) {
            // Stale-while-revalidate: cached shows instantly,
            // fresh fetch below replaces it (short feed TTL in
            // effect because the query itself rotates).
            renderResults(isFeed ? freshOrder(cached) : cached);
            statusText.setText("");
        } else if (!hasResults) {
            renderSkeleton();
            statusText.setText("ভিডিও আনা হচ্ছে…");
        } else {
            statusText.setText("\"" + query + "\" খোঁজা হচ্ছে…");
        }
        bg.execute(() -> {
            try {
                List<Yt.Video> results = Yt.search(this, query, 15, params,
                        msg -> ui(() -> {
                            if (seq == searchSeq)
                                statusText.setText(msg);
                        }));
                ui(() -> {
                    if (seq != searchSeq || feedBox == null) return;
                    if (!results.isEmpty()) {
                        renderResults(isFeed
                                ? freshOrder(results) : results);
                        statusText.setText("");
                    } else if (cached == null || cached.isEmpty()) {
                        hasResults = false;
                        statusText.setText("");
                        renderEmpty("কিছু পাওয়া যায়নি।\nঅন্য নাম দিয়ে খুঁজুন।");
                    }
                });
            } catch (Exception e) {
                String raw = String.valueOf(e.getMessage());
                ui(() -> {
                    if (seq != searchSeq || feedBox == null) return;
                    if (cached != null && !cached.isEmpty()) {
                        statusText.setText(""); // cached feed stays
                    } else if (!hasResults) {
                        statusText.setText("");
                        renderEmpty(Errors.friendly(raw)
                                + "\n\nNet ধীর হলে একটু পরে আবার চেষ্টা করুন।");
                    } else {
                        statusText.setText(Errors.friendly(raw));
                    }
                });
            }
        });
    }

    private void renderResults(List<Yt.Video> results) {
        if (feedBox == null) return;
        feedBox.removeAllViews();
        if ("home".equals(tab)) {
            View cont = continueWatchingRow();
            if (cont != null) feedBox.addView(cont);
        }
        int cardIdx = 0;
        for (Yt.Video v : results) {
            View card = videoCard(v);
            feedBox.addView(card);
            if (!Store.dataSaver() && cardIdx < 8) {
                float density = getResources()
                        .getDisplayMetrics().density;
                card.setCameraDistance(9000 * density);
                card.setPivotY(0f);
                card.setRotationX(10f);
                card.setTranslationY(dp(36));
                card.setAlpha(0f);
                card.animate().rotationX(0f).translationY(0f).alpha(1f)
                        .setStartDelay(cardIdx * 45L)
                        .setDuration(300).start();
            }
            cardIdx++;
        }
        hasResults = !results.isEmpty();
        // Top cards' streams pre-resolved: tap = instant play.
        Yt.prefetchStreams(results, 8);
    }

    /** ▶ Continue watching: resume where he left off. */
    private View continueWatchingRow() {
        java.util.List<Yt.Video> items = new java.util.ArrayList<>();
        for (Yt.Video v : Store.history()) {
            if (Store.resumeMs(v.videoId) > 10000) items.add(v);
            if (items.size() >= 10) break;
        }
        if (items.isEmpty()) return null;
        LinearLayout box = column();
        TextView head = tv("▶ যেখানে ছেড়েছিলেন, সেখান থেকে", 16, Ui.TEXT, true);
        head.setPadding(dp(16), dp(10), dp(16), dp(8));
        box.addView(head);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), 0, dp(12), dp(6));
        for (Yt.Video v : items) {
            LinearLayout card = column();
            card.setClickable(true);
            card.setOnClickListener(x -> WatchActivity.open(this, v, false));
            FrameLayout tw = new FrameLayout(this);
            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(Ui.CARD);
            tw.addView(thumb, new FrameLayout.LayoutParams(dp(190), dp(107)));
            long pos = Store.resumeMs(v.videoId);
            TextView badge = tv("▶ " + Ui.humanDuration(pos / 1000.0)
                    + " থেকে", 11, Ui.TEXT, true);
            badge.setBackground(Ui.rounded(this,
                    Color.argb(200, 0, 0, 0), 6));
            badge.setPadding(dp(5), dp(1), dp(5), dp(1));
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM | Gravity.START;
            blp.setMargins(dp(6), 0, 0, dp(6));
            tw.addView(badge, blp);
            card.addView(tw);
            float cfrac = watchedFrac(v);
            if (cfrac > 0f) card.addView(progressBar(cfrac, 190));
            Img.load(this, Store.dataSaver()
                ? v.thumbnail.replace("mqdefault", "default")
                : v.thumbnail, thumb);
            TextView t = tv(v.title, 13, Ui.TEXT, true);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(dp(2), dp(6), dp(2), 0);
            card.addView(t, new LinearLayout.LayoutParams(dp(190),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 0, dp(12), 0);
            row.addView(card, clp);
        }
        hs.addView(row);
        box.addView(hs);
        return box;
    }

    // ---------------- search suggestions (YouTube-style) ----------------
    private void hideSuggestions() {
        suggestSeq++;
        if (suggestBox != null) suggestBox.setVisibility(View.GONE);
    }

    private void loadSuggestions(String q) {
        final int seq = ++suggestSeq;
        // Recent searches first (🕐), then live suggestions (🔎).
        java.util.List<String> recent = new java.util.ArrayList<>();
        for (String r : Store.recentSearches()) {
            if (q.isEmpty() || r.toLowerCase().contains(q.toLowerCase())) {
                recent.add(r);
            }
        }
        renderSuggestions(recent, null, q);
        if (q.isEmpty()) return;
        bg.execute(() -> {
            try {
                java.util.List<String> sug = Yt.suggest(q);
                ui(() -> {
                    if (seq == suggestSeq) renderSuggestions(recent, sug, q);
                });
            } catch (Exception ignored) {}
        });
    }

    private void renderSuggestions(java.util.List<String> recent,
                                   java.util.List<String> sug, String q) {
        if (suggestBox == null) return;
        suggestBox.removeAllViews();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int shown = 0;
        for (String r : recent) {
            if (shown >= 4 || !seen.add(r.toLowerCase())) continue;
            suggestBox.addView(suggestRow("🕐  " + r, r));
            shown++;
        }
        if (sug != null) {
            for (String t : sug) {
                if (shown >= 10 || !seen.add(t.toLowerCase())) continue;
                suggestBox.addView(suggestRow("🔎  " + t, t));
                shown++;
            }
        }
        suggestBox.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
    }

    private View suggestRow(String label, String query) {
        TextView row = tv(label, 15, Ui.TEXT, false);
        row.setSingleLine(true);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setPadding(dp(18), dp(12), dp(18), dp(12));
        row.setClickable(true);
        row.setOnClickListener(v -> {
            hideSuggestions();
            suppressWatcher = true;
            searchInput.setText(query);
            searchInput.setSelection(query.length());
            suppressWatcher = false;
            Store.addRecentSearch(query);
            loadFeed(query);
        });
        return row;
    }

    /** Honest empty/error state with retry — never a blank black feed. */
    private void renderEmpty(String message) {
        if (feedBox == null) return;
        feedBox.removeAllViews();
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(28), dp(56), dp(28), dp(28));
        TextView icon = tv("M▶", 26, Color.WHITE, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(Ui.rounded(this,
                Color.parseColor("#e60000"), 12));
        box.addView(icon, new LinearLayout.LayoutParams(dp(64), dp(48)));
        TextView msg = tv(message, 15, Ui.TEXT, false);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, dp(18), 0, dp(18));
        box.addView(msg);
        Button retry = Ui.btn(this, "⟳ আবার চেষ্টা করুন",
                Color.WHITE, Color.BLACK);
        retry.setOnClickListener(x -> loadFeed(currentQuery, currentParams));
        box.addView(retry);
        feedBox.addView(box);
    }

    private void renderSkeleton() {
        if (feedBox == null) return;
        feedBox.removeAllViews();
        int w = getResources().getDisplayMetrics().widthPixels;
        for (int i = 0; i < 3; i++) {
            LinearLayout card = column();
            View thumb = new View(this);
            thumb.setBackgroundColor(Color.parseColor("#2e2e2e"));
            card.addView(thumb, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setPadding(dp(14), dp(12), dp(14), dp(18));
            View ava = new View(this);
            ava.setBackground(Ui.rounded(this, Color.parseColor("#3d3d3d"), 99));
            meta.addView(ava, new LinearLayout.LayoutParams(dp(42), dp(42)));
            LinearLayout lines = column();
            lines.setPadding(dp(12), dp(2), 0, 0);
            View l1 = new View(this);
            l1.setBackground(Ui.rounded(this, Color.parseColor("#3d3d3d"), 7));
            lines.addView(l1, new LinearLayout.LayoutParams(dp(230), dp(14)));
            View l2 = new View(this);
            l2.setBackground(Ui.rounded(this, Color.parseColor("#3d3d3d"), 7));
            LinearLayout.LayoutParams l2lp =
                    new LinearLayout.LayoutParams(dp(140), dp(12));
            l2lp.setMargins(0, dp(8), 0, 0);
            lines.addView(l2, l2lp);
            meta.addView(lines);
            card.addView(meta);
            feedBox.addView(card);
        }
    }

    /** YouTube-app card: big thumbnail, channel avatar+name, green ↓. */
    View videoCard(Yt.Video v) { return videoCardFor(this, v); }

    View videoCardFor(android.content.Context ctx, Yt.Video v) {
        LinearLayout card = Ui.column(ctx);
        card.setBackgroundColor(Ui.BG);
        card.setClickable(true);
        card.setOnClickListener(x -> WatchActivity.open(ctx, v, musicMode));
        card.setOnLongClickListener(x -> {
            showCardMenu(ctx, v);
            return true;
        });

        FrameLayout thumbWrap = new FrameLayout(ctx);
        ImageView thumb = new ImageView(ctx);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(Ui.CARD);
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        thumbWrap.addView(thumb, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
        if (v.durationSec > 0) {
            TextView dur = Ui.tv(ctx, Ui.humanDuration(v.durationSec), 12, Ui.TEXT, true);
            dur.setBackground(Ui.rounded(ctx, Color.argb(200, 0, 0, 0), 6));
            dur.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 2), Ui.dp(ctx, 6), Ui.dp(ctx, 2));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.gravity = Gravity.BOTTOM | Gravity.END;
            dlp.setMargins(0, 0, Ui.dp(ctx, 10), Ui.dp(ctx, 10));
            thumbWrap.addView(dur, dlp);
        }
        card.addView(thumbWrap);
        Img.load(ctx, v.thumbnail, thumb);

        LinearLayout meta = new LinearLayout(ctx);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 20));

        View avatarView = Ui.avatar(ctx, v.channel, v.avatarUrl, 42);
        avatarView.setClickable(true);
        avatarView.setOnClickListener(x -> ChannelActivity.open(
                ctx, v.channelId, v.channel, v.avatarUrl));
        meta.addView(avatarView,
                new LinearLayout.LayoutParams(Ui.dp(ctx, 42), Ui.dp(ctx, 42)));

        LinearLayout texts = Ui.column(ctx);
        texts.setPadding(Ui.dp(ctx, 12), 0, Ui.dp(ctx, 4), 0);
        TextView title = Ui.tv(ctx, v.title, 15, Ui.TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        String sub = YtFormat.subLine(v.channel, v.viewCount, v.timestampSec,
                System.currentTimeMillis());
        if (!sub.isEmpty()) {
            TextView subView = Ui.tv(ctx, sub, 13, Ui.MUTED, false);
            subView.setMaxLines(1);
            subView.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(subView);
        }
        meta.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button dl = new Button(ctx);
        dl.setText("↓");
        dl.setTextSize(18);
        dl.setTextColor(Color.parseColor("#052e16"));
        dl.setBackground(Ui.rounded(ctx, Ui.GREEN, 99));
        dl.setPadding(0, 0, 0, 0);
        dl.setMinWidth(0);
        dl.setMinimumWidth(0);
        dl.setOnClickListener(x -> WatchActivity.download((android.app.Activity) ctx, v, false));
        meta.addView(dl, new LinearLayout.LayoutParams(Ui.dp(ctx, 42), Ui.dp(ctx, 42)));

        Button menu = new Button(ctx);
        menu.setText("⋮");
        menu.setTextSize(20);
        menu.setTextColor(Ui.TEXT);
        menu.setBackgroundColor(Color.TRANSPARENT);
        menu.setPadding(0, 0, 0, 0);
        menu.setMinWidth(0);
        menu.setMinimumWidth(0);
        menu.setOnClickListener(x -> showCardMenu(ctx, v));
        meta.addView(menu, new LinearLayout.LayoutParams(Ui.dp(ctx, 36), Ui.dp(ctx, 42)));

        card.addView(meta);
        return card;
    }

    private void showCardMenu(android.content.Context ctx, Yt.Video v) {
        String favLabel = Store.isFavorite(v.videoId)
                ? "Library থেকে সরান" : "Library-তে রাখুন";
        new AlertDialog.Builder(ctx)
                .setTitle(v.title)
                .setItems(new String[]{"▶ Play করুন", "🎵 Audio only শুনুন",
                        "↓ Download করুন", favLabel, "↗ Share করুন",
                        Store.isWatchLater(v.videoId)
                                ? "⏰ পরে দেখার list থেকে সরান"
                                : "⏰ পরে দেখব",
                        Store.isSubscribed(v.channelId, v.channel)
                                ? "🔔 " + v.channel + " follow বন্ধ করুন"
                                : "🔔 " + v.channel + " Subscribe করুন"},
                        (d, which) -> {
                            switch (which) {
                                case 0: WatchActivity.open(ctx, v, musicMode); break;
                                case 1: WatchActivity.open(ctx, v, true); break;
                                case 2: WatchActivity.download((android.app.Activity) ctx, v, false); break;
                                case 3:
                                    boolean now = Store.toggleFavorite(v);
                                    android.widget.Toast.makeText(ctx, now ? "Library-তে রাখা হয়েছে" : "Library থেকে সরানো হয়েছে", android.widget.Toast.LENGTH_SHORT).show();
                                    break;
                                case 4: shareVideo(ctx, v); break;
                                case 5:
                                    boolean later = Store.toggleWatchLater(v);
                                    android.widget.Toast.makeText(ctx, later ? "পরে দেখার list-এ রাখা হয়েছে" : "List থেকে সরানো হয়েছে", android.widget.Toast.LENGTH_SHORT).show();
                                    break;
                                case 6:
                                    boolean subbed = Store.toggleSubscribe(v);
                                    android.widget.Toast.makeText(ctx, subbed ? "🔔 " + v.channel + " follow করা হয়েছে" : "Follow বন্ধ করা হয়েছে", android.widget.Toast.LENGTH_SHORT).show();
                                    break;
                            }
                        })
                .show();
    }

    void shareVideo(Yt.Video v) { shareVideo(this, v); }

    void shareVideo(android.content.Context ctx, Yt.Video v) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, v.title + "\n" + v.url());
        ctx.startActivity(Intent.createChooser(send, "Share করুন"));
    }

    // ---------------- Subscriptions page ----------------
    private View subsPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout page = column();
        page.setPadding(0, dp(14), 0, dp(20));
        TextView head = tv("🔔 সাবস্ক্রিপশন", 20, Ui.TEXT, true);
        head.setPadding(dp(16), 0, dp(16), dp(4));
        page.addView(head);
        java.util.List<Store.Channel> subs = Store.subscriptions();
        if (subs.isEmpty()) {
            TextView empty = tv("এখনো কোনো channel follow করেননি।\n\n"
                    + "ভিডিও খুলে channel-এর নামের পাশে Subscribe চাপলেই "
                    + "সেই channel-এর নতুন ভিডিও এখানে আসবে — "
                    + "Gmail login লাগবে না।", 14, Ui.MUTED, false);
            empty.setPadding(dp(16), dp(12), dp(16), dp(8));
            page.addView(empty);
            scroll.addView(page);
            return scroll;
        }
        // Followed channels row (real logos)
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(4));
        for (Store.Channel c : subs) {
            LinearLayout item = column();
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.addView(Ui.avatar(this, c.name, c.avatarUrl, 52));
            TextView n = tv(c.name, 11, Ui.TEXT, false);
            n.setMaxLines(1);
            n.setEllipsize(TextUtils.TruncateAt.END);
            n.setGravity(Gravity.CENTER);
            item.addView(n, new LinearLayout.LayoutParams(dp(72),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.setMargins(0, 0, dp(10), 0);
            row.addView(item, ilp);
        }
        hs.addView(row);
        page.addView(hs);
        TextView status = tv("নতুন ভিডিও আনা হচ্ছে…", 13, Ui.MUTED, false);
        status.setPadding(dp(16), dp(10), dp(16), dp(4));
        page.addView(status);
        LinearLayout box = column();
        page.addView(box);
        scroll.addView(page);
        bg.execute(() -> {
            java.util.List<Yt.Video> all =
                    java.util.Collections.synchronizedList(
                            new java.util.ArrayList<>());
            java.util.List<java.util.concurrent.Future<?>> futs =
                    new java.util.ArrayList<>();
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(4);
            for (Store.Channel c : subs) {
                futs.add(pool.submit(() ->
                        all.addAll(Yt.channelLatest(c.id, c.name, 6))));
            }
            for (java.util.concurrent.Future<?> f : futs) {
                try { f.get(8, java.util.concurrent.TimeUnit.SECONDS); }
                catch (Exception ignored) {}
            }
            pool.shutdownNow();
            all.sort((a, b) -> Long.compare(b.timestampSec, a.timestampSec));
            java.util.List<Yt.Video> top = all.size() > 25
                    ? new java.util.ArrayList<>(all.subList(0, 25)) : all;
            ui(() -> {
                status.setText(top.isEmpty()
                        ? "নতুন ভিডিও আনা যায়নি — net check করে আবার আসুন।"
                        : "সবচেয়ে নতুন আগে");
                for (Yt.Video v : top) box.addView(videoCard(v));
                Yt.prefetchStreams(top, 6);
            });
        });
        return scroll;
    }

    // ---------------- Library page ----------------
    private View libraryPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout page = column();
        page.setPadding(0, dp(14), 0, dp(20));
        TextView head = tv("Library", 20, Ui.TEXT, true);
        head.setPadding(dp(16), 0, dp(16), dp(4));
        page.addView(head);

        page.addView(downloadedSection());

        List<Yt.Video> favs = Store.favorites();
        TextView favHead = tv("★ পছন্দের ভিডিও", 16, Ui.TEXT, true);
        favHead.setPadding(dp(16), dp(12), dp(16), dp(8));
        page.addView(favHead);
        if (favs.isEmpty()) {
            TextView empty = tv("এখনো কিছু রাখা হয়নি। ভিডিওতে চেপে ধরে "
                    + "\"Library-তে রাখুন\" চাপলেই এখানে থাকবে।",
                    13, Ui.MUTED, false);
            empty.setPadding(dp(16), 0, dp(16), dp(8));
            page.addView(empty);
        } else {
            for (Yt.Video v : favs) page.addView(videoCard(v));
        }

        List<Yt.Video> later = Store.watchLater();
        TextView laterHead = tv("⏰ পরে দেখব", 16, Ui.TEXT, true);
        laterHead.setPadding(dp(16), dp(14), dp(16), dp(8));
        page.addView(laterHead);
        if (later.isEmpty()) {
            TextView empty = tv("ভিডিওতে চেপে ধরে \"পরে দেখব\" চাপলে "
                    + "এখানে থাকবে, একটার পর একটা নিজে চলবে।",
                    13, Ui.MUTED, false);
            empty.setPadding(dp(16), 0, dp(16), dp(8));
            page.addView(empty);
        } else {
            for (Yt.Video v : later) page.addView(videoCard(v));
        }

        List<Yt.Video> hist = Store.history();
        // v2.3: full watch history, newest first.
        LinearLayout histHead = new LinearLayout(this);
        histHead.setOrientation(LinearLayout.HORIZONTAL);
        histHead.setGravity(Gravity.CENTER_VERTICAL);
        histHead.setPadding(dp(16), dp(14), dp(16), dp(8));
        histHead.addView(tv("🕘 History — আগে যা দেখেছেন", 16, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!hist.isEmpty()) {
            Button clear = Ui.btn(this, "মুছুন", Ui.CHIP, Ui.RED);
            clear.setTextSize(12);
            clear.setOnClickListener(x -> {
                Store.clearHistory();
                showTab("library");
            });
            histHead.addView(clear);
        }
        page.addView(histHead);
        if (hist.isEmpty()) {
            TextView empty = tv("ভিডিও দেখলেই এখানে history থাকবে।",
                    13, Ui.MUTED, false);
            empty.setPadding(dp(16), 0, dp(16), dp(8));
            page.addView(empty);
        } else {
            for (Yt.Video v : hist) page.addView(historyRow(v));
        }
        scroll.addView(page);
        return scroll;
    }

    /** Red watched-progress bar (fraction 0..1), YouTube-style. */
    private View progressBar(float frac, int widthDp) {
        FrameLayout track = new FrameLayout(this);
        track.setBackgroundColor(Color.parseColor("#3a3a3a"));
        View fill = new View(this);
        fill.setBackgroundColor(Ui.BRAND);
        int w = Math.max(0, Math.min(widthDp,
                Math.round(widthDp * frac)));
        track.addView(fill, new FrameLayout.LayoutParams(
                dp(w), dp(4)));
        track.setLayoutParams(new LinearLayout.LayoutParams(
                dp(widthDp), dp(4)));
        return track;
    }

    private float watchedFrac(Yt.Video v) {
        long pos = Store.resumeMs(v.videoId);
        long dur = Store.resumeDurationMs(v.videoId);
        if (dur <= 0 && v.durationSec > 0) {
            dur = (long) (v.durationSec * 1000);
        }
        if (pos <= 0 || dur <= 0) return 0f;
        return Math.min(1f, (float) pos / (float) dur);
    }

    private String watchedWhen(long ms) {
        if (ms <= 0) return "";
        java.util.Calendar c = java.util.Calendar.getInstance();
        java.util.Calendar w = java.util.Calendar.getInstance();
        w.setTimeInMillis(ms);
        String time = new java.text.SimpleDateFormat("h:mm a",
                java.util.Locale.US).format(new java.util.Date(ms));
        if (c.get(java.util.Calendar.YEAR)
                == w.get(java.util.Calendar.YEAR)
                && c.get(java.util.Calendar.DAY_OF_YEAR)
                == w.get(java.util.Calendar.DAY_OF_YEAR)) {
            return "আজ " + time;
        }
        c.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (c.get(java.util.Calendar.YEAR)
                == w.get(java.util.Calendar.YEAR)
                && c.get(java.util.Calendar.DAY_OF_YEAR)
                == w.get(java.util.Calendar.DAY_OF_YEAR)) {
            return "গতকাল " + time;
        }
        return new java.text.SimpleDateFormat("d MMM, h:mm a",
                java.util.Locale.US).format(new java.util.Date(ms));
    }

    /** v2.3 History row: thumbnail, title, channel, when watched,
     *  how much watched (progress bar + time). Tap resumes from
     *  the exact saved position. */
    private View historyRow(Yt.Video v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(16), dp(8), dp(16), dp(8));
        row.setClickable(true);
        row.setOnClickListener(x -> WatchActivity.open(this, v, false));
        row.setOnLongClickListener(x -> {
            showCardMenu(this, v);
            return true;
        });
        LinearLayout thumbCol = column();
        FrameLayout tw = new FrameLayout(this);
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(Ui.CARD);
        tw.addView(thumb, new FrameLayout.LayoutParams(
                dp(160), dp(90)));
        long pos = Store.resumeMs(v.videoId);
        if (pos > 10000) {
            TextView badge = tv("▶ "
                    + Ui.humanDuration(pos / 1000.0) + " থেকে",
                    11, Ui.TEXT, true);
            badge.setBackground(Ui.rounded(this,
                    Color.argb(200, 0, 0, 0), 6));
            badge.setPadding(dp(5), dp(1), dp(5), dp(1));
            FrameLayout.LayoutParams blp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM | Gravity.START;
            blp.setMargins(dp(6), 0, 0, dp(6));
            tw.addView(badge, blp);
        }
        thumbCol.addView(tw);
        float frac = watchedFrac(v);
        if (frac > 0f) thumbCol.addView(progressBar(frac, 160));
        row.addView(thumbCol);
        Img.load(this, Store.dataSaver()
                ? v.thumbnail.replace("mqdefault", "default")
                : v.thumbnail, thumb);
        LinearLayout texts = column();
        texts.setPadding(dp(12), 0, 0, 0);
        TextView t = tv(v.title, 14, Ui.TEXT, true);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(t);
        if (!v.channel.isEmpty()) {
            texts.addView(tv(v.channel, 12, Ui.MUTED, false));
        }
        long dur = Store.resumeDurationMs(v.videoId);
        if (dur <= 0 && v.durationSec > 0) {
            dur = (long) (v.durationSec * 1000);
        }
        String meta = "";
        if (pos > 0 && dur > 0) {
            meta = Ui.humanDuration(pos / 1000.0) + " / "
                    + Ui.humanDuration(dur / 1000.0) + " দেখা হয়েছে";
        } else if (dur > 0) {
            meta = Ui.humanDuration(dur / 1000.0);
        }
        String when = watchedWhen(v.watchedAtMs);
        if (!when.isEmpty()) {
            meta = meta.isEmpty() ? when : meta + " • " + when;
        }
        if (!meta.isEmpty()) {
            texts.addView(tv(meta, 12, Ui.MUTED, false));
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    /** Downloaded videos inside MRTube: Downloads/MRTube, offline play. */
    private View downloadedSection() {
        LinearLayout box = column();
        TextView head = tv("⬇ Download করা ভিডিও (net ছাড়াই চলবে)",
                16, Ui.TEXT, true);
        head.setPadding(dp(16), dp(12), dp(16), dp(8));
        box.addView(head);
        java.util.List<String[]> files = new java.util.ArrayList<>();
        // v2.0: Gallery Movies/MRTube first (auto-saved downloads).
        try {
            android.database.Cursor c = getContentResolver().query(
                    android.provider.MediaStore.Video.Media
                            .EXTERNAL_CONTENT_URI,
                    new String[]{
                            android.provider.MediaStore.Video.Media._ID,
                            android.provider.MediaStore.Video.Media
                                    .DISPLAY_NAME,
                            android.provider.MediaStore.Video.Media.SIZE},
                    android.provider.MediaStore.Video.Media.RELATIVE_PATH
                            + " LIKE ?",
                    new String[]{"%MRTube%"},
                    android.provider.MediaStore.Video.Media.DATE_ADDED
                            + " DESC");
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    android.net.Uri uri = android.content.ContentUris
                            .withAppendedId(android.provider.MediaStore
                                    .Video.Media.EXTERNAL_CONTENT_URI, id);
                    files.add(new String[]{c.getString(1),
                            uri.toString(), String.valueOf(c.getLong(2))});
                }
                c.close();
            }
        } catch (Exception ignored) {}
        try {
            android.database.Cursor c = getContentResolver().query(
                    android.provider.MediaStore.Downloads
                            .EXTERNAL_CONTENT_URI,
                    new String[]{
                            android.provider.MediaStore.Downloads._ID,
                            android.provider.MediaStore.Downloads.DISPLAY_NAME,
                            android.provider.MediaStore.Downloads.SIZE},
                    android.provider.MediaStore.Downloads.RELATIVE_PATH
                            + " LIKE ?",
                    new String[]{"%MRTube%"},
                    android.provider.MediaStore.Downloads.DATE_ADDED
                            + " DESC");
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    long size = c.getLong(2);
                    android.net.Uri uri = android.content.ContentUris
                            .withAppendedId(android.provider.MediaStore
                                    .Downloads.EXTERNAL_CONTENT_URI, id);
                    files.add(new String[]{name, uri.toString(),
                            String.valueOf(size)});
                }
                c.close();
            }
        } catch (Exception ignored) {}
        if (files.isEmpty()) {
            TextView empty = tv("এখনো download করা ভিডিও নেই। ভিডিওর পাশে "
                    + "সবুজ ↓ চাপলেই এখানে আসবে, net ছাড়াই চলবে।",
                    13, Ui.MUTED, false);
            empty.setPadding(dp(16), 0, dp(16), dp(8));
            box.addView(empty);
            return box;
        }
        for (String[] f : files) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            row.setClickable(true);
            row.setOnClickListener(x ->
                    WatchActivity.openLocal(this, f[1], f[0]));
            LinearLayout texts = column();
            TextView t = tv("▶ " + f[0], 14, Ui.TEXT, true);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(t);
            long mb = 0;
            try { mb = Long.parseLong(f[2]) / (1024 * 1024); }
            catch (Exception ignored) {}
            texts.addView(tv(mb + " MB • offline", 12, Ui.MUTED, false));
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            box.addView(row);
        }
        return box;
    }

    // ---------------- আমি / Profile page (v2.6, his screenshot) ----------------
    private Button pillBtn(String text, int bg, int fg) {
        Button b = Ui.btn(this, text, bg, fg);
        b.setBackground(Ui.rounded(this, bg, 99));
        b.setTextSize(15);
        b.setPadding(dp(18), dp(12), dp(18), dp(12));
        return b;
    }

    private View historyCard(Yt.Video v) {
        LinearLayout card = column();
        card.setPadding(0, 0, dp(14), 0);
        card.setClickable(true);
        card.setOnClickListener(x -> WatchActivity.open(this, v, false));
        FrameLayout tw = new FrameLayout(this);
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(Ui.CARD);
        tw.addView(thumb, new FrameLayout.LayoutParams(dp(200), dp(112)));
        Img.load(this, v.thumbnail, thumb);
        if (v.durationSec > 0) {
            TextView dur = tv(Ui.humanDuration(v.durationSec), 11,
                    Color.WHITE, true);
            dur.setBackground(Ui.rounded(this,
                    Color.argb(200, 0, 0, 0), 6));
            dur.setPadding(dp(5), dp(1), dp(5), dp(1));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.gravity = Gravity.BOTTOM | Gravity.END;
            dlp.setMargins(0, 0, dp(6), dp(6));
            tw.addView(dur, dlp);
        }
        card.addView(tw);
        float frac = watchedFrac(v);
        if (frac > 0f) card.addView(progressBar(frac, 200));
        TextView t = tv(v.title, 14, Ui.TEXT, true);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(0, dp(8), 0, 0);
        card.addView(t, new LinearLayout.LayoutParams(dp(200),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (!v.channel.isEmpty()) {
            card.addView(tv(v.channel, 12, Ui.MUTED, false));
        }
        return card;
    }

    private int countDownloads() {
        int n = 0;
        try {
            android.database.Cursor c = getContentResolver().query(
                    android.provider.MediaStore.Video.Media
                            .EXTERNAL_CONTENT_URI,
                    new String[]{android.provider.MediaStore.Video
                            .Media._ID},
                    android.provider.MediaStore.Video.Media.RELATIVE_PATH
                            + " LIKE ?",
                    new String[]{"%MRTube%"}, null);
            if (c != null) { n += c.getCount(); c.close(); }
        } catch (Exception ignored) {}
        return n;
    }

    private View musicSection() {
        LinearLayout box = column();
        java.util.List<String[]> files = new java.util.ArrayList<>();
        try {
            android.database.Cursor c = getContentResolver().query(
                    android.provider.MediaStore.Audio.Media
                            .EXTERNAL_CONTENT_URI,
                    new String[]{
                            android.provider.MediaStore.Audio.Media._ID,
                            android.provider.MediaStore.Audio.Media
                                    .DISPLAY_NAME},
                    android.provider.MediaStore.Audio.Media.RELATIVE_PATH
                            + " LIKE ?",
                    new String[]{"%MRTube%"},
                    android.provider.MediaStore.Audio.Media.DATE_ADDED
                            + " DESC");
            if (c != null) {
                while (c.moveToNext()) {
                    android.net.Uri uri = android.content.ContentUris
                            .withAppendedId(android.provider.MediaStore
                                    .Audio.Media.EXTERNAL_CONTENT_URI,
                                    c.getLong(0));
                    files.add(new String[]{c.getString(1),
                            uri.toString()});
                }
                c.close();
            }
        } catch (Exception ignored) {}
        if (files.isEmpty()) {
            TextView empty = tv("এখনো download করা গান নেই। ভিডিও থেকে "
                    + "Audio download করলেই এখানে থাকবে।",
                    13, Ui.MUTED, false);
            empty.setPadding(dp(16), dp(8), dp(16), dp(8));
            box.addView(empty);
            return box;
        }
        for (String[] f : files) {
            TextView row = tv("🎵  " + f[0], 14, Ui.TEXT, false);
            row.setPadding(dp(16), dp(12), dp(16), dp(12));
            row.setClickable(true);
            row.setOnClickListener(x ->
                    WatchActivity.openLocal(this, f[1], f[0]));
            box.addView(row);
        }
        return box;
    }

    private View mePage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        LinearLayout page = column();
        // v2.6: profile UI same type as his YouTube screenshot —
        // Accounts pill, bell/search/gear, photo+name+handle,
        // View channel / Premium pills, History row, Library
        // chips, Downloads row. All data is real local data;
        // no Gmail login (Google blocks it, told honestly).
        page.setPadding(0, dp(10), 0, dp(24));
        LinearLayout inner = column();
        inner.setPadding(dp(16), 0, dp(16), 0);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        Button accounts = pillBtn("Accounts  ⌄",
                Color.parseColor("#1b2340"), Color.WHITE);
        accounts.setOnClickListener(x -> new AlertDialog.Builder(this)
                .setTitle("Mojahid Mia")
                .setMessage("@MojahidMia-oz4sk\n\nএটা এই phone-এর local "
                        + "profile। Gmail login MRTube-তে হয় না — "
                        + "Google অন্য app-এ login করতে দেয় না, আর "
                        + "password নেওয়া নিরাপদও না। History, "
                        + "Library, Subscribe সব এই phone-এই থাকে।")
                .setPositiveButton("ঠিক আছে", null).show());
        topRow.addView(accounts);
        View spacer = new View(this);
        topRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        String[][] icons = {{"🔔", "subs"}, {"🔍", "search"},
                {"⚙", "settings"}};
        for (String[] ic : icons) {
            TextView icon = tv(ic[0], 22, Ui.TEXT, false);
            icon.setPadding(dp(12), dp(6), dp(4), dp(6));
            icon.setClickable(true);
            icon.setOnClickListener(x -> {
                if ("subs".equals(ic[1])) showTab("subs");
                else if ("search".equals(ic[1])) {
                    showTab("home");
                    if (searchInput != null) searchInput.requestFocus();
                } else toast("Settings নিচে আছে ↓");
            });
            topRow.addView(icon);
        }
        inner.addView(topRow);

        LinearLayout profileRow = new LinearLayout(this);
        profileRow.setOrientation(LinearLayout.HORIZONTAL);
        profileRow.setGravity(Gravity.CENTER_VERTICAL);
        profileRow.setPadding(0, dp(22), 0, 0);
        profileRow.addView(profilePhotoView(84));
        LinearLayout names = column();
        names.setPadding(dp(18), 0, 0, 0);
        names.addView(tv("Mojahid Mia", 27, Ui.TEXT, true));
        names.addView(tv("@MojahidMia-oz4sk", 14,
                Color.parseColor("#8ab4f8"), false));
        profileRow.addView(names);
        inner.addView(profileRow);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(20), 0, 0);
        Button viewChannel = pillBtn("View channel",
                Color.parseColor("#c2d7ff"), Color.BLACK);
        viewChannel.setOnClickListener(x -> showTab("subs"));
        btnRow.addView(viewChannel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button premium = pillBtn("MRTube PREMIUM চালু আছে",
                Color.parseColor("#1f2430"), Color.WHITE);
        premium.setTextSize(13);
        premium.setOnClickListener(x ->
                toast("MRTube PREMIUM চালু আছে ✅ ad ছাড়াই চলবে"));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        plp.setMargins(dp(12), 0, 0, 0);
        btnRow.addView(premium, plp);
        inner.addView(btnRow);
        page.addView(inner);

        // History > horizontal cards, real local history.
        TextView histHead = tv("History  ›", 22, Ui.TEXT, true);
        histHead.setPadding(dp(16), dp(26), dp(16), dp(12));
        histHead.setClickable(true);
        histHead.setOnClickListener(x -> showTab("library"));
        page.addView(histHead);
        List<Yt.Video> hist = Store.history();
        if (hist.isEmpty()) {
            TextView empty = tv("ভিডিও দেখলেই এখানে history থাকবে।",
                    13, Ui.MUTED, false);
            empty.setPadding(dp(16), 0, dp(16), dp(8));
            page.addView(empty);
        } else {
            HorizontalScrollView hscroll = new HorizontalScrollView(this);
            hscroll.setHorizontalScrollBarEnabled(false);
            LinearLayout hrow = new LinearLayout(this);
            hrow.setOrientation(LinearLayout.HORIZONTAL);
            hrow.setPadding(dp(16), 0, dp(4), 0);
            for (Yt.Video v : hist) hrow.addView(historyCard(v));
            hscroll.addView(hrow);
            page.addView(hscroll);
        }

        // Library + chips filtering real local lists.
        TextView libHead = tv("Library", 22, Ui.TEXT, true);
        libHead.setPadding(dp(16), dp(26), dp(16), dp(12));
        page.addView(libHead);
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(dp(16), 0, dp(16), dp(6));
        LinearLayout libBox = column();
        String[] libChips = {"Recent  ⌄", "Downloaded", "Playlists",
                "Music"};
        java.util.List<Button> libBtns = new java.util.ArrayList<>();
        for (int i = 0; i < libChips.length; i++) {
            final int idx = i;
            Button chip = pillBtn(libChips[i], Ui.CHIP, Ui.TEXT);
            chip.setTextSize(14);
            chip.setPadding(dp(16), dp(10), dp(16), dp(10));
            LinearLayout.LayoutParams clp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) clp.setMargins(dp(10), 0, 0, 0);
            chip.setOnClickListener(x -> {
                for (Button b : libBtns) {
                    b.setBackground(Ui.rounded(this, Ui.CHIP, 99));
                    b.setTextColor(Ui.TEXT);
                }
                chip.setBackground(Ui.rounded(this, Color.WHITE, 99));
                chip.setTextColor(Color.BLACK);
                libBox.removeAllViews();
                if (idx == 0) {
                    List<Yt.Video> h = Store.history();
                    if (h.isEmpty()) {
                        TextView e = tv("এখনো কিছু দেখা হয়নি।", 13,
                                Ui.MUTED, false);
                        e.setPadding(dp(16), dp(8), dp(16), dp(8));
                        libBox.addView(e);
                    } else {
                        for (Yt.Video v : h) {
                            libBox.addView(historyRow(v));
                        }
                    }
                } else if (idx == 1) {
                    libBox.addView(downloadedSection());
                } else if (idx == 2) {
                    List<Yt.Video> later = Store.watchLater();
                    List<Yt.Video> favs = Store.favorites();
                    if (later.isEmpty() && favs.isEmpty()) {
                        TextView e = tv("⏰ পরে দেখব আর ★ পছন্দের "
                                + "ভিডিও এখানে থাকবে।", 13,
                                Ui.MUTED, false);
                        e.setPadding(dp(16), dp(8), dp(16), dp(8));
                        libBox.addView(e);
                    }
                    for (Yt.Video v : later) {
                        libBox.addView(videoCard(v));
                    }
                    for (Yt.Video v : favs) {
                        libBox.addView(videoCard(v));
                    }
                } else {
                    libBox.addView(musicSection());
                }
            });
            libBtns.add(chip);
            chipRow.addView(chip, clp);
        }
        page.addView(chipRow);

        // Downloads row with thumbnail + count, tap = Library.
        LinearLayout dlRow = new LinearLayout(this);
        dlRow.setOrientation(LinearLayout.HORIZONTAL);
        dlRow.setGravity(Gravity.CENTER_VERTICAL);
        dlRow.setPadding(dp(16), dp(14), dp(16), dp(6));
        dlRow.setClickable(true);
        dlRow.setOnClickListener(x -> showTab("library"));
        FrameLayout dlThumb = new FrameLayout(this);
        ImageView dlImg = new ImageView(this);
        dlImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        dlImg.setBackgroundColor(Ui.CARD);
        dlThumb.addView(dlImg, new FrameLayout.LayoutParams(
                dp(170), dp(96)));
        if (!hist.isEmpty()) Img.load(this, hist.get(0).thumbnail, dlImg);
        TextView dlArrow = tv("↓", 34, Color.WHITE, true);
        dlArrow.setGravity(Gravity.CENTER);
        dlThumb.addView(dlArrow, new FrameLayout.LayoutParams(
                dp(170), dp(96)));
        dlRow.addView(dlThumb);
        LinearLayout dlTexts = column();
        dlTexts.setPadding(dp(18), 0, 0, 0);
        dlTexts.addView(tv("Downloads", 19, Ui.TEXT, true));
        int dlCount = countDownloads();
        dlTexts.addView(tv(dlCount + "টা ভিডিও • net ছাড়াই চলবে",
                13, Ui.MUTED, false));
        dlRow.addView(dlTexts);
        page.addView(dlRow);
        page.addView(libBox);
        if (!libBtns.isEmpty()) libBtns.get(0).performClick();

        TextView settingsHead = tv("Settings", 20, Ui.TEXT, true);
        settingsHead.setPadding(dp(16), dp(24), dp(16), 0);
        page.addView(settingsHead);
        LinearLayout settingsBox = column();
        settingsBox.setPadding(dp(16), 0, dp(16), 0);
        page.addView(settingsBox);

        settingsBox.addView(tv("MRTube Premium • Developer: Mujahid • Version "
                + Updater.currentVersionName(this), 12, Ui.MUTED, false));
        settingsBox.addView(settingRow("🔒 Phone lock করলেও audio চলবে",
                "Screen বন্ধ হলেও গান/ওয়াজ শোনা যাবে",
                Store.backgroundAudio(), on -> Store.setBackgroundAudio(on)));
        settingsBox.addView(settingRow("📉 Data saver",
                "ধীর net-এ 240p-তে চলবে, ছবিও ছোট আসবে — data কম খরচ",
                Store.dataSaver(), on -> Store.setDataSaver(on)));
        settingsBox.addView(settingRow("⏭ একটার পর একটা নিজে চলবে",
                "ভিডিও শেষ হলে পরেরটা (পরে দেখার list আগে) নিজে শুরু",
                Store.autoplayNext(), on -> Store.setAutoplayNext(on)));
        settingsBox.addView(settingRow("🌙 রাতে চোখের আরাম",
                "Extra dark + নরম লেখা, রাতে চোখে কম লাগবে",
                Store.nightMode(), on -> {
                    Store.setNightMode(on);
                    Ui.applyNight(on);
                    showTab("me");
                }));
        settingsBox.addView(settingRow("🪟 Floating video",
                "অন্য app-এ গেলেও কোণায় ছোট window-তে ভিডিও",
                Store.floatingVideo(), on -> Store.setFloatingVideo(on)));

        Button update = Ui.btn(this,
                "⟳ Update check করুন — app-এর ভিতরেই update হবে",
                Ui.BRAND, Color.WHITE);
        update.setBackground(Ui.brandGradient(this, 99));
        update.setTextSize(15);
        update.setPadding(dp(16), dp(14), dp(16), dp(14));
        update.setOnClickListener(x -> manualUpdateCheck(update));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.setMargins(0, dp(16), 0, 0);
        settingsBox.addView(update, ulp);

        Button engine = Ui.btn(this, "🛠 Video engine update করুন", Ui.CHIP, Ui.TEXT);
        engine.setOnClickListener(x -> {
            engine.setText("Engine update হচ্ছে…");
            engine.setEnabled(false);
            bg.execute(() -> {
                try {
                    Engine.updateBlocking(this);
                    ui(() -> {
                        engine.setText("🛠 Video engine update করুন");
                        engine.setEnabled(true);
                        toast("Engine update হয়ে গেছে ✅");
                    });
                } catch (Exception e) {
                    ui(() -> {
                        engine.setText("🛠 Video engine update করুন");
                        engine.setEnabled(true);
                        toast(Errors.friendly(String.valueOf(e.getMessage())));
                    });
                }
            });
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.setMargins(0, dp(10), 0, 0);
        settingsBox.addView(engine, elp);

        TextView about = tv("\nকেন Gmail login নেই?\n"
                + "Google নিজের app ছাড়া অন্য app-এ Gmail login করতে দেয় না, "
                + "আর আপনার Gmail password এই app-এ নেওয়া নিরাপদও না। "
                + "তাই MRTube কখনো password চাইবে না — login ছাড়াই feed, "
                + "search, play, download সব চলবে। শুধু আপনার YouTube "
                + "subscription list-টা আসবে না।\n\n"
                + "ভিডিওতে ad আসবে না, সরাসরি play হবে। "
                + "কোনো ভিডিও না চললে \"Video engine update\" চেপে আবার চেষ্টা করুন।\n\n"
                + "নতুন সুবিধা: 🔔 Subscribe (Gmail ছাড়াই channel follow), "
                + "⏰ পরে দেখব list, ▶ যেখানে ছেড়েছিলেন সেখান থেকে, "
                + "🌙 Sleep timer (রাতে ওয়াজ/গান শুনতে শুনতে ঘুম), "
                + "📉 Data saver, আজকের / সবচেয়ে বেশি দেখা chip।",
                13, Ui.MUTED, false);
        settingsBox.addView(about);

        scroll.addView(page);
        return scroll;
    }

    private interface Toggle { void onChange(boolean on); }

    private View settingRow(String title, String subtitle, boolean value,
                            Toggle toggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.rounded(this, Ui.CARD, 16));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(12), 0, 0);
        row.setLayoutParams(lp);
        LinearLayout texts = column();
        texts.addView(tv(title, 14, Ui.TEXT, true));
        texts.addView(tv(subtitle, 12, Ui.MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(value);
        sw.setOnCheckedChangeListener((b, on) -> toggle.onChange(on));
        row.addView(sw);
        return row;
    }

    // ---------------- update ----------------
    private void autoUpdateCheck() {
        Updater.Info cached = Updater.cached(this);
        if (cached != null && cached.updateAvailable) {
            showUpdateDialog(cached);
            return;
        }
        if (!Updater.shouldAutoCheck(this)) return;
        bg.execute(() -> {
            try {
                Updater.Info info = Updater.check(this);
                if (info.updateAvailable) ui(() -> showUpdateDialog(info));
            } catch (Exception ignored) {
                // Repo may not exist yet — stay quiet, manual check explains.
            }
        });
    }

    private void manualUpdateCheck(Button btn) {
        btn.setText("Update খোঁজা হচ্ছে…");
        btn.setEnabled(false);
        bg.execute(() -> {
            try {
                Updater.Info info = Updater.check(this);
                ui(() -> {
                    btn.setText("⟳ App Update check করুন");
                    btn.setEnabled(true);
                    if (info.updateAvailable) showUpdateDialog(info);
                    else toast("আপনার version-টাই সবচেয়ে নতুন ✅ ("
                            + Updater.currentVersionName(this) + ")");
                });
            } catch (Exception e) {
                ui(() -> {
                    btn.setText("⟳ App Update check করুন");
                    btn.setEnabled(true);
                    toast(String.valueOf(e.getMessage()));
                });
            }
        });
    }

    private void showUpdateDialog(Updater.Info info) {
        new AlertDialog.Builder(this)
                .setTitle("🔄 নতুন update এসেছে — v" + info.versionName)
                .setMessage((info.notesBn == null || info.notesBn.isEmpty()
                        ? "এখন update করবেন?" : info.notesBn)
                        + "\n\nApp-এর ভিতরেই download হবে, আলাদা করে "
                        + "নামাতে হবে না। শেষে শুধু একবার Install চাপবেন।")
                .setPositiveButton("এখন update করুন", (d, w) -> downloadUpdate(info))
                .setNegativeButton("পরে", null)
                .show();
    }

    private void downloadUpdate(Updater.Info info) {
        // In-app update with visible progress; one final Android
        // Install tap at the end (Android rule, told honestly).
        android.app.ProgressDialog pd = new android.app.ProgressDialog(this);
        pd.setTitle("🔄 MRTube v" + info.versionName + " update হচ্ছে");
        pd.setMessage("Download হচ্ছে… শেষ হলে শুধু Install চাপবেন।");
        pd.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        bg.execute(() -> {
            try {
                File apk = Updater.downloadApk(this, info,
                        (downloaded, total, speed) -> ui(() -> {
                            if (total > 0) {
                                pd.setProgress((int) (downloaded * 100
                                        / total));
                            }
                            pd.setMessage("Download হচ্ছে… "
                                    + DownloadService.humanBytes(downloaded)
                                    + (total > 0 ? "/"
                                            + DownloadService.humanBytes(total)
                                            : "")
                                    + (speed > 0 ? " • "
                                            + DownloadService.humanBytes(speed)
                                            + "/s" : ""));
                        }));
                ui(() -> { pd.dismiss(); installApk(apk); });
            } catch (Exception e) {
                ui(() -> {
                    pd.dismiss();
                    toast("Update download হয়নি। "
                            + Errors.friendly(String.valueOf(e.getMessage())));
                });
            }
        });
    }

    private void installApk(File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(this,
                    "com.mojahid.mrtube.fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri,
                    "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            toast("Install খোলা যায়নি। Settings থেকে \"অজানা app install\" "
                    + "allow করে আবার চেষ্টা করুন।");
        }
    }
}
