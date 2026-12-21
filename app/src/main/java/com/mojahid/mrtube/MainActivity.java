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
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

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
    private String tab = "home";
    private final Map<String, Button> navButtons = new HashMap<>();

    // feed/search state
    private LinearLayout feedBox;
    private TextView statusText;
    private EditText searchInput;
    private boolean suppressWatcher = false;
    private int searchSeq = 0;
    private boolean hasResults = false;
    private String activeChip = "সব";
    private boolean musicMode = false;
    private final Map<String, Button> chipButtons = new HashMap<>();
    private Runnable pendingSearch;
    private LinearLayout suggestBox;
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
        Ui.applyNight(Store.nightMode());
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }

        LinearLayout root = column();
        root.setBackgroundColor(Ui.BG);
        pageHost = new FrameLayout(this);
        root.addView(pageHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bottomNav());
        setContentView(root);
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

    @Override
    protected void onResume() {
        super.onResume();
        // Library/history may have changed in WatchActivity.
        if ("library".equals(tab) || "me".equals(tab) || "subs".equals(tab)) showTab(tab);
    }

    // ---------------- bottom nav ----------------
    private View bottomNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(Ui.BG);
        nav.setPadding(dp(6), dp(6), dp(6), dp(10));
        String[][] tabs = {
                {"home", "⌂\nHome"}, {"shorts", "▶\nShorts"},
                {"subs", "🔔\nসাবস্ক্রিপশন"},
                {"library", "▦\nLibrary"}, {"me", "👤\nআমি"}};
        for (String[] t : tabs) {
            Button b = new Button(this);
            b.setText(t[1]);
            b.setTextSize(10);
            b.setAllCaps(false);
            b.setBackgroundColor(Color.TRANSPARENT);
            b.setPadding(dp(2), dp(4), dp(2), dp(4));
            b.setOnClickListener(v -> showTab(t[0]));
            nav.addView(b, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            navButtons.put(t[0], b);
        }
        return nav;
    }

    private void showTab(String which) {
        tab = which;
        for (Map.Entry<String, Button> e : navButtons.entrySet()) {
            e.getValue().setTextColor(
                    e.getKey().equals(which) ? Ui.TEXT : Ui.MUTED);
        }
        pageHost.removeAllViews();
        switch (which) {
            case "shorts": ShortsActivity.open(this); break;
            case "subs": pageHost.addView(subsPage()); break;
            case "library": pageHost.addView(libraryPage()); break;
            case "me": pageHost.addView(mePage()); break;
            default: pageHost.addView(feedPage(false)); break;
        }
    }

    // ---------------- feed / search page ----------------
    private View feedPage(boolean shorts) {
        LinearLayout page = column();
        page.setBackgroundColor(Ui.BG);

        // Header: logo + MRTube + search
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(12), dp(14), dp(6));
        TextView logo = tv("M▶", 17, Ui.TEXT, true);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(Ui.gradient(this,
                new int[]{Ui.VIOLET, Ui.CYAN}, 12));
        header.addView(logo, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout names = column();
        names.setPadding(dp(10), 0, 0, 0);
        names.addView(tv(shorts ? "Shorts" : "MRTube", 19, Ui.TEXT, true));
        names.addView(tv("by Mujahid • ad ছাড়া", 11, Ui.MUTED, false));
        header.addView(names);
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button musicBtn = Ui.btn(this, musicMode ? "🎵 গান ON" : "🎵 গান",
                musicMode ? Ui.GREEN : Ui.CHIP,
                musicMode ? Color.parseColor("#052e16") : Ui.TEXT);
        musicBtn.setTextSize(13);
        musicBtn.setOnClickListener(x -> {
            musicMode = !musicMode;
            toast(musicMode
                    ? "🎵 গান mode ON — ভিডিওতে tap করলে শুধু গান চলবে, "
                            + "phone lock করলেও শোনা যাবে"
                    : "🎵 গান mode OFF");
            showTab(tab);
        });
        header.addView(musicBtn);
        page.addView(header);

        // Search box (instant: debounce + cache, old results stay)
        searchInput = new EditText(this);
        searchInput.setHint("🔎 ভিডিও খুঁজুন…");
        searchInput.setHintTextColor(Ui.MUTED);
        searchInput.setTextColor(Ui.TEXT);
        searchInput.setTextSize(15);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setBackground(Ui.rounded(this, Ui.CHIP, 99));
        searchInput.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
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

        if (!shorts) {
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
                    loadFeed(cat[1], chipParams(cat[0]));
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, dp(8), 0);
                chipRow.addView(chip, lp);
                chipButtons.put(cat[0], chip);
            }
            chipScroll.addView(chipRow);
            page.addView(chipScroll);
            refreshChips();
        }

        statusText = tv("", 13, Ui.MUTED, false);
        statusText.setPadding(dp(16), dp(2), dp(16), dp(2));
        page.addView(statusText);

        ScrollView scroll = new ScrollView(this);
        feedBox = column();
        scroll.addView(feedBox);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        hasResults = false;
        if (shorts) loadFeed("বাংলা shorts ভিডিও");
        else loadFeed(chipQuery(activeChip), chipParams(activeChip));
        return page;
    }

    private String chipQuery(String chip) {
        for (String[] cat : CATS) if (cat[0].equals(chip)) return cat[1];
        return Yt.FEED_QUERY;
    }

    private void refreshChips() {
        for (Map.Entry<String, Button> e : chipButtons.entrySet()) {
            boolean sel = e.getKey().equals(activeChip);
            e.getValue().setBackground(
                    Ui.rounded(this, sel ? Color.WHITE : Ui.CHIP, 99));
            e.getValue().setTextColor(sel ? Color.BLACK : Ui.TEXT);
        }
    }

    /** Instant: cached results render now, fresh replace when they arrive. */
    private void loadFeed(String query) { loadFeed(query, ""); }

    private void loadFeed(String query, String params) {
        final int seq = ++searchSeq;
        Yt.cancelSearch();
        List<Yt.Video> cached = Yt.cachedSearch(this, query, params);
        if (cached != null && !cached.isEmpty()) {
            renderResults(cached);
            statusText.setText("");
        } else if (!hasResults) {
            renderSkeleton();
            statusText.setText("ভিডিও আনা হচ্ছে…");
        } else {
            statusText.setText("\"" + query + "\" খোঁজা হচ্ছে…");
        }
        bg.execute(() -> {
            try {
                List<Yt.Video> results = Yt.search(this, query, 15, params);
                ui(() -> {
                    if (seq != searchSeq || feedBox == null) return;
                    if (!results.isEmpty()) {
                        renderResults(results);
                        statusText.setText("");
                    } else if (cached == null || cached.isEmpty()) {
                        feedBox.removeAllViews();
                        hasResults = false;
                        statusText.setText("কিছু পাওয়া যায়নি। অন্য নাম দিয়ে খুঁজুন।");
                    }
                });
            } catch (Exception e) {
                String raw = String.valueOf(e.getMessage());
                ui(() -> {
                    if (seq != searchSeq || feedBox == null) return;
                    if (cached != null && !cached.isEmpty()) {
                        statusText.setText(""); // cached feed stays
                    } else {
                        if (!hasResults) feedBox.removeAllViews();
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
        for (Yt.Video v : results) feedBox.addView(videoCard(v));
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

    private void renderSkeleton() {
        if (feedBox == null) return;
        feedBox.removeAllViews();
        int w = getResources().getDisplayMetrics().widthPixels;
        for (int i = 0; i < 3; i++) {
            LinearLayout card = column();
            View thumb = new View(this);
            thumb.setBackgroundColor(Ui.CARD);
            card.addView(thumb, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setPadding(dp(14), dp(12), dp(14), dp(18));
            View ava = new View(this);
            ava.setBackground(Ui.rounded(this, Color.parseColor("#242424"), 99));
            meta.addView(ava, new LinearLayout.LayoutParams(dp(42), dp(42)));
            LinearLayout lines = column();
            lines.setPadding(dp(12), dp(2), 0, 0);
            View l1 = new View(this);
            l1.setBackground(Ui.rounded(this, Color.parseColor("#242424"), 7));
            lines.addView(l1, new LinearLayout.LayoutParams(dp(230), dp(14)));
            View l2 = new View(this);
            l2.setBackground(Ui.rounded(this, Color.parseColor("#242424"), 7));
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
        LinearLayout histHead = new LinearLayout(this);
        histHead.setOrientation(LinearLayout.HORIZONTAL);
        histHead.setGravity(Gravity.CENTER_VERTICAL);
        histHead.setPadding(dp(16), dp(14), dp(16), dp(8));
        histHead.addView(tv("🕘 আগে দেখেছেন", 16, Ui.TEXT, true),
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
            for (Yt.Video v : hist) page.addView(videoCard(v));
        }
        scroll.addView(page);
        return scroll;
    }

    /** Downloaded videos inside MRTube: Downloads/MRTube, offline play. */
    private View downloadedSection() {
        LinearLayout box = column();
        TextView head = tv("⬇ Download করা ভিডিও (net ছাড়াই চলবে)",
                16, Ui.TEXT, true);
        head.setPadding(dp(16), dp(12), dp(16), dp(8));
        box.addView(head);
        java.util.List<String[]> files = new java.util.ArrayList<>();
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

    // ---------------- আমি page ----------------
    private View mePage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout page = column();
        page.setPadding(dp(16), dp(16), dp(16), dp(24));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView logo = tv("M▶", 20, Ui.TEXT, true);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(Ui.gradient(this,
                new int[]{Ui.VIOLET, Ui.CYAN}, 14));
        head.addView(logo, new LinearLayout.LayoutParams(dp(54), dp(54)));
        LinearLayout names = column();
        names.setPadding(dp(12), 0, 0, 0);
        names.addView(tv("MRTube", 21, Ui.TEXT, true));
        names.addView(tv("Developer: Mujahid • Version "
                + Updater.currentVersionName(this), 12, Ui.MUTED, false));
        head.addView(names);
        page.addView(head);

        page.addView(settingRow("🔒 Phone lock করলেও audio চলবে",
                "Screen বন্ধ হলেও গান/ওয়াজ শোনা যাবে",
                Store.backgroundAudio(), on -> Store.setBackgroundAudio(on)));
        page.addView(settingRow("📉 Data saver",
                "ধীর net-এ 240p-তে চলবে, ছবিও ছোট আসবে — data কম খরচ",
                Store.dataSaver(), on -> Store.setDataSaver(on)));
        page.addView(settingRow("⏭ একটার পর একটা নিজে চলবে",
                "ভিডিও শেষ হলে পরেরটা (পরে দেখার list আগে) নিজে শুরু",
                Store.autoplayNext(), on -> Store.setAutoplayNext(on)));
        page.addView(settingRow("🌙 রাতে চোখের আরাম",
                "Extra dark + নরম লেখা, রাতে চোখে কম লাগবে",
                Store.nightMode(), on -> {
                    Store.setNightMode(on);
                    Ui.applyNight(on);
                    showTab("me");
                }));
        page.addView(settingRow("🪟 Floating video",
                "অন্য app-এ গেলেও কোণায় ছোট window-তে ভিডিও",
                Store.floatingVideo(), on -> Store.setFloatingVideo(on)));

        Button update = Ui.btn(this, "⟳ App Update check করুন", Ui.CHIP, Ui.TEXT);
        update.setOnClickListener(x -> manualUpdateCheck(update));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.setMargins(0, dp(16), 0, 0);
        page.addView(update, ulp);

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
        page.addView(engine, elp);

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
        page.addView(about);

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
                .setMessage(info.notesBn == null || info.notesBn.isEmpty()
                        ? "এখন update করবেন?" : info.notesBn)
                .setPositiveButton("এখন update করুন", (d, w) -> downloadUpdate(info))
                .setNegativeButton("পরে", null)
                .show();
    }

    private void downloadUpdate(Updater.Info info) {
        toast("Update download হচ্ছে… শেষ হলে Install চাপবেন।");
        bg.execute(() -> {
            try {
                File apk = Updater.downloadApk(this, info, null);
                ui(() -> installApk(apk));
            } catch (Exception e) {
                ui(() -> toast("Update download হয়নি। "
                        + Errors.friendly(String.valueOf(e.getMessage()))));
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
