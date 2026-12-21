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
    private final Map<String, Button> chipButtons = new HashMap<>();
    private Runnable pendingSearch;

    private static final String[][] CATS = {
            {"সব", Yt.FEED_QUERY},
            {"গান", "বাংলা গান"},
            {"ওয়াজ", "বাংলা ওয়াজ"},
            {"খবর", "বাংলাদেশ খবর আজ"},
            {"সিনেমা", "বাংলা সিনেমা"},
            {"খেলা", "ক্রিকেট খেলা"},
    };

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
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Library/history may have changed in WatchActivity.
        if ("library".equals(tab) || "me".equals(tab)) showTab(tab);
    }

    // ---------------- bottom nav ----------------
    private View bottomNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(Ui.BG);
        nav.setPadding(dp(6), dp(6), dp(6), dp(10));
        String[][] tabs = {
                {"home", "⌂\nHome"}, {"shorts", "▶\nShorts"},
                {"library", "▦\nLibrary"}, {"me", "👤\nআমি"}};
        for (String[] t : tabs) {
            Button b = new Button(this);
            b.setText(t[1]);
            b.setTextSize(11);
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
            case "shorts": pageHost.addView(feedPage(true)); break;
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
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (suppressWatcher) return;
                String q = s.toString().trim();
                if (pendingSearch != null) uiHandler.removeCallbacks(pendingSearch);
                if (q.length() < 2) return;
                pendingSearch = () -> {
                    Store.addRecentSearch(q);
                    loadFeed(q);
                };
                uiHandler.postDelayed(pendingSearch, 450);
            }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            String q = searchInput.getText().toString().trim();
            if (!q.isEmpty()) {
                Store.addRecentSearch(q);
                loadFeed(q);
            }
            return true;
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
                    refreshChips();
                    loadFeed(cat[1]);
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
        loadFeed(shorts ? "বাংলা shorts ভিডিও" : chipQuery(activeChip));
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
    private void loadFeed(String query) {
        final int seq = ++searchSeq;
        Yt.cancelSearch();
        List<Yt.Video> cached = Yt.cachedSearch(this, query);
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
                List<Yt.Video> results = Yt.search(this, query, 10);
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
        for (Yt.Video v : results) feedBox.addView(videoCard(v));
        hasResults = !results.isEmpty();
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
    View videoCard(Yt.Video v) {
        LinearLayout card = column();
        card.setBackgroundColor(Ui.BG);
        card.setClickable(true);
        card.setOnClickListener(x -> WatchActivity.open(this, v, false));
        card.setOnLongClickListener(x -> {
            showCardMenu(v);
            return true;
        });

        FrameLayout thumbWrap = new FrameLayout(this);
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(Ui.CARD);
        int w = getResources().getDisplayMetrics().widthPixels;
        thumbWrap.addView(thumb, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16));
        if (v.durationSec > 0) {
            TextView dur = tv(Ui.humanDuration(v.durationSec), 12, Ui.TEXT, true);
            dur.setBackground(Ui.rounded(this, Color.argb(200, 0, 0, 0), 6));
            dur.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.gravity = Gravity.BOTTOM | Gravity.END;
            dlp.setMargins(0, 0, dp(10), dp(10));
            thumbWrap.addView(dur, dlp);
        }
        card.addView(thumbWrap);
        Img.load(this, v.thumbnail, thumb);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setPadding(dp(14), dp(12), dp(8), dp(20));

        TextView avatar = tv(YtFormat.channelInitial(v.channel), 17, Ui.TEXT, true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(Ui.rounded(this,
                Ui.AVATAR_COLORS[YtFormat.channelColorIndex(v.channel)], 99));
        meta.addView(avatar, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout texts = column();
        texts.setPadding(dp(12), 0, dp(4), 0);
        TextView title = tv(v.title, 15, Ui.TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        String sub = YtFormat.subLine(v.channel, v.viewCount, v.timestampSec,
                System.currentTimeMillis());
        if (!sub.isEmpty()) {
            TextView subView = tv(sub, 13, Ui.MUTED, false);
            subView.setMaxLines(1);
            subView.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(subView);
        }
        meta.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button dl = new Button(this);
        dl.setText("↓");
        dl.setTextSize(18);
        dl.setTextColor(Color.parseColor("#052e16"));
        dl.setBackground(Ui.rounded(this, Ui.GREEN, 99));
        dl.setPadding(0, 0, 0, 0);
        dl.setMinWidth(0);
        dl.setMinimumWidth(0);
        dl.setOnClickListener(x -> WatchActivity.download(this, v, false));
        meta.addView(dl, new LinearLayout.LayoutParams(dp(42), dp(42)));

        card.addView(meta);
        return card;
    }

    private void showCardMenu(Yt.Video v) {
        String favLabel = Store.isFavorite(v.videoId)
                ? "Library থেকে সরান" : "Library-তে রাখুন";
        new AlertDialog.Builder(this)
                .setTitle(v.title)
                .setItems(new String[]{"▶ Play করুন", "🎵 Audio only শুনুন",
                        "↓ Download করুন", favLabel, "↗ Share করুন"},
                        (d, which) -> {
                            switch (which) {
                                case 0: WatchActivity.open(this, v, false); break;
                                case 1: WatchActivity.open(this, v, true); break;
                                case 2: WatchActivity.download(this, v, false); break;
                                case 3:
                                    boolean now = Store.toggleFavorite(v);
                                    toast(now ? "Library-তে রাখা হয়েছে"
                                            : "Library থেকে সরানো হয়েছে");
                                    break;
                                case 4: shareVideo(v); break;
                            }
                        })
                .show();
    }

    void shareVideo(Yt.Video v) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, v.title + "\n" + v.url());
        startActivity(Intent.createChooser(send, "Share করুন"));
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
                + "কোনো ভিডিও না চললে \"Video engine update\" চেপে আবার চেষ্টা করুন।",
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
