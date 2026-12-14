package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/**
 * Auction House + Bazaar section for the in-game mod menu.
 *  - Bazaar: every item listed in assets/bazaar.json, details from GET /api/public/bazaar?item=NAME
 *  - Auction House: GET /api/public/auctions?page=N (paged), tap a listing for full details
 *  - Item pictures: GET /api/public/wiki-image?name=NAME (CraftersGPT image rendering URL)
 */
public final class CraftersMarketView extends LinearLayout {
    // >>> Public address of the server running cmc-aiw-with-files-calc.js (no trailing slash) <<<
    private static final String API_BASE = "https://craftersgpt.wisp.uno";
    // Item picture endpoint (original image bytes). Item name is appended URL-encoded.
    private static final String IMAGE_URL = API_BASE + "/api/public/wiki-image?name=";
    // Put your list at: app/src/main/assets/bazaar.json
    private static final String BAZAAR_ASSET = "bazaar.json";
    private static final int BAZAAR_PAGE = 40;

    private static final int COLOR_BACKGROUND = Color.rgb(20, 22, 26);
    private static final int COLOR_PANEL = Color.rgb(31, 34, 40);
    private static final int COLOR_PANEL_ALT = Color.rgb(43, 48, 57);
    private static final int COLOR_TEXT = Color.rgb(239, 242, 247);
    private static final int COLOR_MUTED = Color.rgb(160, 169, 181);
    private static final int COLOR_ACCENT = Color.rgb(116, 175, 132);
    private static final int COLOR_BUY = Color.rgb(104, 176, 255);
    private static final int COLOR_SELL = Color.rgb(255, 168, 96);
    private static final int COLOR_GOLD = Color.rgb(240, 192, 64);

    private enum Mode { BAZAAR, AUCTION }

    private final Activity activity;
    private final Context assetContext;
    private final OkHttpClient client;
    private final LruCache<String, Bitmap> imageCache = new LruCache<>(220);
    private final Set<String> imageMisses = java.util.Collections.synchronizedSet(new HashSet<String>());

    private final TextView statusView, backButton, tabBazaar, tabAuction;
    private final LinearLayout tabs, searchBox;
    private final EditText searchInput;
    private final ScrollView scrollView;
    private final LinearLayout content;

    private Mode mode = Mode.BAZAAR;
    private int screen = 0; // 0 list, 1 detail
    private int savedScrollY = 0;
    private int requestToken;
    private Call activeCall;
    private boolean started;

    // bazaar
    private final List<String> bazaarItems = new ArrayList<>(); // display names
    private boolean bazaarLoaded;
    private int bazaarLimit = BAZAAR_PAGE;

    // auction
    private final List<JSONObject> auctions = new ArrayList<>();
    private int auctionPage = 0;
    private int auctionTotalPages = 1;
    private boolean auctionLoaded, auctionLoading;
    private String auctionError;

    public CraftersMarketView(Activity activity, Context assetContext) {
        super(activity);
        this.activity = activity;
        this.assetContext = assetContext == null ? activity : assetContext;
        setOrientation(VERTICAL);
        setPadding(dp(12), dp(10), dp(12), dp(10));
        setBackgroundColor(COLOR_BACKGROUND);
        client = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .build();

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        addView(header, new LayoutParams(-1, -2));

        backButton = text("‹ Back", 12, COLOR_ACCENT, true);
        backButton.setPadding(dp(8), dp(5), dp(12), dp(5));
        backButton.setVisibility(GONE);
        backButton.setOnClickListener(v -> goBack());
        header.addView(backButton);

        statusView = text("Auction House & Bazaar", 11, COLOR_MUTED, false);
        statusView.setPadding(dp(4), dp(2), dp(4), dp(8));
        header.addView(statusView, new LinearLayout.LayoutParams(0, -2, 1f));

        tabs = new LinearLayout(activity);
        tabs.setOrientation(HORIZONTAL);
        LayoutParams tp = new LayoutParams(-1, -2);
        tp.bottomMargin = dp(8);
        addView(tabs, tp);
        tabBazaar = makeTab("Bazaar", Mode.BAZAAR);
        tabAuction = makeTab("Auction House", Mode.AUCTION);

        searchBox = new LinearLayout(activity);
        searchBox.setOrientation(HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(8), dp(2), dp(8), dp(2));
        searchBox.setBackground(rounded(COLOR_PANEL, 12));
        LayoutParams sp = new LayoutParams(-1, -2);
        sp.bottomMargin = dp(8);
        addView(searchBox, sp);

        searchInput = new EditText(activity);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(14);
        searchInput.setTextColor(COLOR_TEXT);
        searchInput.setHintTextColor(COLOR_MUTED);
        searchInput.setBackgroundColor(Color.TRANSPARENT);
        searchInput.setPadding(dp(5), dp(8), dp(5), dp(8));
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        searchBox.addView(searchInput, new LinearLayout.LayoutParams(0, -2, 1f));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (screen != 0) return;
                bazaarLimit = BAZAAR_PAGE;
                renderList();
            }
        });

        scrollView = new ScrollView(activity);
        scrollView.setFillViewport(true);
        content = new LinearLayout(activity);
        content.setOrientation(VERTICAL);
        content.setPadding(dp(2), dp(2), dp(2), dp(10));
        scrollView.addView(content, new ScrollView.LayoutParams(-1, -2));
        addView(scrollView, new LayoutParams(-1, 0, 1f));

        applyMode();
    }

    // ------------------------------------------------------------------ lifecycle

    public void attachTo(FrameLayout container) {
        ViewGroup parent = (ViewGroup) getParent();
        if (parent != null) parent.removeView(this);
        container.removeAllViews();
        container.addView(this, new FrameLayout.LayoutParams(-1, -1));
    }

    public void start() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!started) {
            started = true;
            loadBazaarList();
        }
        if (mode == Mode.AUCTION && screen == 0 && !auctionLoaded && !auctionLoading) loadAuctionPage(auctionPage);
    }

    public void stop() {
        requestToken++;
        if (activeCall != null) activeCall.cancel();
        activeCall = null;
        auctionLoading = false;
    }

    // ------------------------------------------------------------------ tabs / nav

    private TextView makeTab(String label, Mode target) {
        TextView tab = text(label, 12, COLOR_MUTED, false);
        tab.setGravity(Gravity.CENTER);
        tab.setPadding(dp(14), dp(8), dp(14), dp(8));
        tab.setOnClickListener(v -> {
            if (mode == target && screen == 0) return;
            requestToken++;
            if (activeCall != null) activeCall.cancel();
            mode = target;
            screen = 0;
            searchInput.setText("");
            bazaarLimit = BAZAAR_PAGE;
            applyMode();
            if (mode == Mode.AUCTION && !auctionLoaded && !auctionLoading) loadAuctionPage(auctionPage);
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        p.rightMargin = dp(6);
        tabs.addView(tab, p);
        return tab;
    }

    private void applyMode() {
        style(tabBazaar, mode == Mode.BAZAAR);
        style(tabAuction, mode == Mode.AUCTION);
        backButton.setVisibility(GONE);
        tabs.setVisibility(VISIBLE);
        searchBox.setVisibility(VISIBLE);
        searchInput.setHint(mode == Mode.BAZAAR ? "Search bazaar items" : "Search this page (item or seller)");
        renderList();
    }

    private void style(TextView tab, boolean active) {
        tab.setTextColor(active ? Color.WHITE : COLOR_MUTED);
        tab.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
        tab.setBackground(rounded(active ? COLOR_ACCENT : COLOR_PANEL, 9));
    }

    private void goBack() {
        requestToken++;
        if (activeCall != null) activeCall.cancel();
        screen = 0;
        applyMode();
        final int y = savedScrollY;
        scrollView.post(() -> scrollView.scrollTo(0, y));
    }

    private void enterDetail() {
        savedScrollY = scrollView.getScrollY();
        screen = 1;
        tabs.setVisibility(GONE);
        searchBox.setVisibility(GONE);
        backButton.setVisibility(VISIBLE);
        content.removeAllViews();
        scrollView.post(() -> scrollView.scrollTo(0, 0));
    }

    private void renderList() {
        if (mode == Mode.BAZAAR) renderBazaarList(); else renderAuctionList();
    }

    // ------------------------------------------------------------------ bazaar list

    private void loadBazaarList() {
        new Thread(() -> {
            List<String> names = new ArrayList<>();
            try (InputStream in = assetContext.getAssets().open(BAZAAR_ASSET)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                parseBazaarJson(out.toString("UTF-8").trim(), names);
            } catch (Exception e) {
                // fall back to the activity's own assets
                try (InputStream in = activity.getAssets().open(BAZAAR_ASSET)) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    parseBazaarJson(out.toString("UTF-8").trim(), names);
                } catch (Exception ignored) {}
            }
            runOnUi(() -> {
                bazaarItems.clear();
                bazaarItems.addAll(names);
                bazaarLoaded = true;
                if (screen == 0 && mode == Mode.BAZAAR) renderBazaarList();
            });
        }).start();
    }

    /** Accepts ["Name", ...] | [{name|title|itemName|displayName|id|itemId: ...}, ...] | {"ID": "Name" | {name:..}, ...} */
    private void parseBazaarJson(String raw, List<String> out) throws Exception {
        Set<String> seen = new HashSet<>();
        if (raw.startsWith("[")) {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) addBazaarName(out, seen, nameOf(arr.opt(i), null));
        } else {
            JSONObject obj = new JSONObject(raw);
            JSONArray inner = firstArray(obj);
            if (inner != null) {
                for (int i = 0; i < inner.length(); i++) addBazaarName(out, seen, nameOf(inner.opt(i), null));
            } else {
                Iterator<String> keys = obj.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    addBazaarName(out, seen, nameOf(obj.opt(key), key));
                }
            }
        }
        java.util.Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
    }

    private JSONArray firstArray(JSONObject obj) {
        for (String k : new String[]{"items", "products", "bazaar", "data", "list"}) {
            JSONArray a = obj.optJSONArray(k);
            if (a != null) return a;
        }
        return null;
    }

    private String nameOf(Object o, String fallbackId) {
        if (o instanceof String) return looksLikeId((String) o) ? humanize((String) o) : (String) o;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (String k : new String[]{"name", "title", "itemName", "displayName", "item"}) {
                String v = j.optString(k, "");
                if (!v.isEmpty()) return looksLikeId(v) ? humanize(v) : v;
            }
            for (String k : new String[]{"id", "itemId", "item_id", "product_id"}) {
                String v = j.optString(k, "");
                if (!v.isEmpty()) return humanize(v);
            }
        }
        return fallbackId == null ? null : humanize(fallbackId);
    }

    private void addBazaarName(List<String> out, Set<String> seen, String name) {
        if (name == null) return;
        name = name.trim();
        if (name.isEmpty() || !seen.add(name.toLowerCase(Locale.ROOT))) return;
        out.add(name);
    }

    private static boolean looksLikeId(String s) {
        return s.indexOf(' ') < 0 && s.indexOf('_') >= 0 && s.equals(s.toUpperCase(Locale.ROOT));
    }

    private void renderBazaarList() {
        content.removeAllViews();
        if (!bazaarLoaded) {
            setStatus("Bazaar");
            addInfo("Loading item list...");
            return;
        }
        if (bazaarItems.isEmpty()) {
            setStatus("Bazaar");
            addInfo("No items found. Put your list in app/src/main/assets/" + BAZAAR_ASSET);
            return;
        }
        String q = searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String n : bazaarItems) if (q.isEmpty() || n.toLowerCase(Locale.ROOT).contains(q)) matches.add(n);
        setStatus("Bazaar · " + matches.size() + " items");
        if (matches.isEmpty()) {
            addInfo("No bazaar items match \"" + q + "\".");
            return;
        }
        int shown = Math.min(bazaarLimit, matches.size());
        for (int i = 0; i < shown; i++) {
            final String name = matches.get(i);
            itemRow(name, name, "Tap to see live prices", "›", COLOR_MUTED, v -> openBazaarItem(name));
        }
        if (shown < matches.size()) {
            TextView more = text("Show more (" + (matches.size() - shown) + " left)", 12, Color.WHITE, true);
            more.setGravity(Gravity.CENTER);
            more.setPadding(dp(14), dp(10), dp(14), dp(10));
            more.setBackground(rounded(COLOR_ACCENT, 9));
            more.setOnClickListener(v -> {
                int y = scrollView.getScrollY();
                bazaarLimit += BAZAAR_PAGE;
                renderBazaarList();
                scrollView.post(() -> scrollView.scrollTo(0, y));
            });
            LayoutParams p = new LayoutParams(-1, -2);
            p.topMargin = dp(4);
            content.addView(more, p);
        }
    }

    // ------------------------------------------------------------------ bazaar detail

    private void openBazaarItem(String name) {
        enterDetail();
        setStatus(name);
        detailHeader(name, name, "Bazaar");
        addInfo("Loading live prices...");
        final int token = ++requestToken;
        get("/api/public/bazaar?item=" + enc(name), token, json -> {
            if (screen != 1) return;
            content.removeAllViews();
            detailHeader(name, name, "Bazaar");
            renderBazaarDetail(json);
        }, err -> {
            content.removeAllViews();
            detailHeader(name, name, "Bazaar");
            addInfo(err.contains("404") ? "The Bazaar has no data for this item." : err);
        });
    }

    private void renderBazaarDetail(JSONObject d) {
        Set<String> shown = new HashSet<>();
        JSONArray buy = d.optJSONArray("buyTopEntries");
        JSONArray sell = d.optJSONArray("sellTopEntries");
        shown.add("buyTopEntries"); shown.add("sellTopEntries");

        LinearLayout stats = new LinearLayout(activity);
        stats.setOrientation(HORIZONTAL);
        content.addView(stats, new LayoutParams(-1, -2));
        double buyBest = bestPrice(buy), sellBest = bestPrice(sell);
        statTile(stats, "Top buy order", Double.isNaN(buyBest) ? "–" : coins(buyBest), COLOR_BUY);
        statTile(stats, "Top sell order", Double.isNaN(sellBest) ? "–" : coins(sellBest), COLOR_SELL);
        LinearLayout stats2 = new LinearLayout(activity);
        stats2.setOrientation(HORIZONTAL);
        content.addView(stats2, new LayoutParams(-1, -2));
        statTile(stats2, "Buy volume", valueText(d.opt("buyVolume")), COLOR_BUY);
        statTile(stats2, "Sell volume", valueText(d.opt("sellVolume")), COLOR_SELL);
        shown.add("buyVolume"); shown.add("sellVolume");
        LinearLayout stats3 = new LinearLayout(activity);
        stats3.setOrientation(HORIZONTAL);
        content.addView(stats3, new LayoutParams(-1, -2));
        statTile(stats3, "Weekly average price", d.has("weeklyAveragePrice") ? coins(d.optDouble("weeklyAveragePrice")) : "–", COLOR_GOLD);
        shown.add("weeklyAveragePrice");

        orderSection("Top buy orders", buy, COLOR_BUY);
        orderSection("Top sell orders", sell, COLOR_SELL);
        otherFields(d, shown);
    }

    private double bestPrice(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Double.NaN;
        JSONObject e = arr.optJSONObject(0);
        if (e == null) return Double.NaN;
        if (e.has("price")) return e.optDouble("price");
        if (e.has("pricePerUnit")) return e.optDouble("pricePerUnit");
        return Double.NaN;
    }

    private void orderSection(String title, JSONArray arr, int color) {
        TextView h = text(title, 12, color, true);
        h.setPadding(dp(4), dp(10), dp(4), dp(5));
        content.addView(h);
        if (arr == null || arr.length() == 0) {
            addInfo("None right now.");
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            if (e == null) continue;
            double price = e.has("price") ? e.optDouble("price") : e.optDouble("pricePerUnit", 0);
            Object qty = e.has("quantity") ? e.opt("quantity") : e.opt("amount");
            Object orders = e.has("orderCount") ? e.opt("orderCount") : e.opt("orders");
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(11), dp(8), dp(11), dp(8));
            row.setBackground(rounded(COLOR_PANEL, 9));
            LayoutParams p = new LayoutParams(-1, -2);
            p.bottomMargin = dp(4);
            content.addView(row, p);
            row.addView(text(coins(price) + " / unit", 13, color, true), new LinearLayout.LayoutParams(0, -2, 1f));
            String meta = valueText(qty) + " items" + (orders == null ? "" : " · " + valueText(orders) + " order(s)");
            row.addView(text(meta, 11, COLOR_MUTED, false));
        }
    }

    // ------------------------------------------------------------------ auction list

    private void loadAuctionPage(int page) {
        auctionLoading = true;
        auctionError = null;
        setStatus("Loading auctions...");
        if (screen == 0 && mode == Mode.AUCTION) renderAuctionList();
        final int token = ++requestToken;
        get("/api/public/auctions?page=" + page, token, json -> {
            auctionLoading = false;
            auctionLoaded = true;
            auctionPage = page;
            auctionTotalPages = Math.max(1, json.optInt("totalPages", 1));
            auctions.clear();
            JSONArray arr = json.optJSONArray("auctions");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) auctions.add(o);
            }
            if (screen == 0 && mode == Mode.AUCTION) {
                renderAuctionList();
                scrollView.post(() -> scrollView.scrollTo(0, 0));
            }
        }, err -> {
            auctionLoading = false;
            auctionError = err;
            if (screen == 0 && mode == Mode.AUCTION) renderAuctionList();
        });
    }

    private void renderAuctionList() {
        content.removeAllViews();
        if (auctionLoading) {
            addInfo("Loading page " + (auctionPage + 1) + "...");
            return;
        }
        if (auctionError != null) {
            setStatus("Auction House");
            addInfo("Couldn't load auctions: " + auctionError);
            addButton("Retry", v -> loadAuctionPage(auctionPage));
            return;
        }
        if (!auctionLoaded) {
            addInfo("Loading...");
            return;
        }
        String q = searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (JSONObject a : auctions) {
            String name = auctionName(a);
            if (!q.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(q)
                    && !a.optString("ownerName", "").toLowerCase(Locale.ROOT).contains(q)) continue;
            shown++;
            boolean bin = "BIN".equalsIgnoreCase(a.optString("type"));
            boolean ended = a.optBoolean("ended", false);
            String sub = (bin ? "BIN" : "Auction") + (a.has("tier") && !a.isNull("tier") ? " · " + a.optString("tier") : "")
                    + (ended ? " · ended" : "") + (a.has("ownerName") ? " · " + a.optString("ownerName") : "");
            itemRow(name, name, sub, shortCoins(currentPrice(a)), bin ? COLOR_ACCENT : COLOR_GOLD, v -> openAuction(a));
        }
        setStatus("Auction House · page " + (auctionPage + 1) + "/" + auctionTotalPages + " · " + shown + " shown");
        if (shown == 0) addInfo(q.isEmpty() ? "No auctions on this page." : "Nothing on this page matches \"" + q + "\".");

        LinearLayout pager = new LinearLayout(activity);
        pager.setOrientation(HORIZONTAL);
        pager.setGravity(Gravity.CENTER);
        LayoutParams pp = new LayoutParams(-1, -2);
        pp.topMargin = dp(6);
        content.addView(pager, pp);
        TextView prev = pagerButton("‹ Prev", auctionPage > 0);
        TextView next = pagerButton("Next ›", auctionPage + 1 < auctionTotalPages);
        TextView label = text("Page " + (auctionPage + 1) + " / " + auctionTotalPages, 12, COLOR_MUTED, false);
        label.setGravity(Gravity.CENTER);
        pager.addView(prev, new LinearLayout.LayoutParams(0, -2, 1f));
        pager.addView(label, new LinearLayout.LayoutParams(0, -2, 1.2f));
        pager.addView(next, new LinearLayout.LayoutParams(0, -2, 1f));
        prev.setOnClickListener(v -> { if (auctionPage > 0) loadAuctionPage(auctionPage - 1); });
        next.setOnClickListener(v -> { if (auctionPage + 1 < auctionTotalPages) loadAuctionPage(auctionPage + 1); });
    }

    private TextView pagerButton(String label, boolean enabled) {
        TextView b = text(label, 12, Color.WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(9), dp(10), dp(9));
        b.setBackground(rounded(COLOR_ACCENT, 9));
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1f : 0.35f);
        return b;
    }

    // ------------------------------------------------------------------ auction detail

    private void openAuction(JSONObject a) {
        enterDetail();
        String name = auctionName(a);
        boolean bin = "BIN".equalsIgnoreCase(a.optString("type"));
        setStatus(name);
        detailHeader(name, name, bin ? "Buy It Now" : "Bidding auction");

        Set<String> shown = new HashSet<>();
        LinearLayout r1 = new LinearLayout(activity);
        r1.setOrientation(HORIZONTAL);
        content.addView(r1, new LayoutParams(-1, -2));
        statTile(r1, bin ? "Price" : (a.optDouble("highestBidAmount", 0) > 0 ? "Highest bid" : "Starting price"),
                coins(currentPrice(a)), COLOR_GOLD);
        statTile(r1, "Type", bin ? "BIN (instant buy)" : "Classic (bidding)", bin ? COLOR_ACCENT : COLOR_BUY);
        shown.add("type"); shown.add("startingPrice"); shown.add("highestBidAmount");

        LinearLayout r2 = new LinearLayout(activity);
        r2.setOrientation(HORIZONTAL);
        content.addView(r2, new LayoutParams(-1, -2));
        statTile(r2, "Quantity", a.has("quantity") ? valueText(a.opt("quantity")) : "1", COLOR_TEXT);
        statTile(r2, "Tier", a.has("tier") && !a.isNull("tier") ? a.optString("tier") : "–", COLOR_TEXT);
        shown.add("quantity"); shown.add("tier");

        LinearLayout r3 = new LinearLayout(activity);
        r3.setOrientation(HORIZONTAL);
        content.addView(r3, new LayoutParams(-1, -2));
        statTile(r3, "Seller", a.optString("ownerName", "–"), COLOR_TEXT);
        if (!bin) statTile(r3, "Bids", valueText(a.opt("bids")), COLOR_TEXT);
        shown.add("ownerName"); shown.add("bids");

        LinearLayout r4 = new LinearLayout(activity);
        r4.setOrientation(HORIZONTAL);
        content.addView(r4, new LayoutParams(-1, -2));
        boolean ended = a.optBoolean("ended", false);
        long endsMs = parseTime(a.opt("endsAt"));
        String ends = ended ? "Ended" : endsMs > 0 ? remaining(endsMs - System.currentTimeMillis()) : "–";
        statTile(r4, "Ends in", ends, ended ? COLOR_MUTED : COLOR_SELL);
        if (endsMs > 0) statTile(r4, "Ends at", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new java.util.Date(endsMs)), COLOR_TEXT);
        shown.add("ended"); shown.add("endsAt"); shown.add("itemName");
        otherFields(a, shown);
    }

    // ------------------------------------------------------------------ shared UI pieces

    private void detailHeader(String imageName, String title, String subtitle) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setBackground(rounded(COLOR_PANEL, 12));
        LayoutParams cp = new LayoutParams(-1, -2);
        cp.bottomMargin = dp(8);
        content.addView(card, cp);
        card.addView(itemImage(imageName, 76), new LinearLayout.LayoutParams(dp(76), dp(76)));
        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(VERTICAL);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, -2, 1f);
        ip.leftMargin = dp(14);
        card.addView(info, ip);
        info.addView(text(title, 17, COLOR_TEXT, true));
        info.addView(text(subtitle, 11, COLOR_ACCENT, false));
    }

    private void statTile(LinearLayout row, String label, String value, int color) {
        LinearLayout tile = new LinearLayout(activity);
        tile.setOrientation(VERTICAL);
        tile.setPadding(dp(11), dp(9), dp(11), dp(9));
        tile.setBackground(rounded(COLOR_PANEL, 10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        p.rightMargin = dp(6);
        p.bottomMargin = dp(6);
        row.addView(tile, p);
        tile.addView(text(label, 10, COLOR_MUTED, false));
        TextView v = text(value, 14, color, true);
        v.setPadding(0, dp(2), 0, 0);
        tile.addView(v);
    }

    private void otherFields(JSONObject d, Set<String> shown) {
        List<String[]> extra = new ArrayList<>();
        Iterator<String> keys = d.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (shown.contains(k)) continue;
            Object v = d.opt(k);
            if (v == null || v == JSONObject.NULL) continue;
            String s = String.valueOf(v);
            if (s.length() > 160) s = s.substring(0, 160) + "…";
            extra.add(new String[]{humanize(k), s});
        }
        if (extra.isEmpty()) return;
        TextView h = text("More details", 12, COLOR_MUTED, true);
        h.setPadding(dp(4), dp(10), dp(4), dp(5));
        content.addView(h);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(VERTICAL);
        box.setPadding(dp(11), dp(6), dp(11), dp(6));
        box.setBackground(rounded(COLOR_PANEL, 10));
        content.addView(box, new LayoutParams(-1, -2));
        for (String[] kv : extra) {
            LinearLayout line = new LinearLayout(activity);
            line.setOrientation(HORIZONTAL);
            line.setPadding(0, dp(4), 0, dp(4));
            box.addView(line);
            line.addView(text(kv[0], 11, COLOR_MUTED, false), new LinearLayout.LayoutParams(0, -2, 0.8f));
            line.addView(text(kv[1], 11, COLOR_TEXT, false), new LinearLayout.LayoutParams(0, -2, 1.2f));
        }
    }

    private void itemRow(String imageName, String title, String subtitle, String right, int rightColor, OnClickListener click) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(9), dp(7), dp(11), dp(7));
        row.setBackground(rounded(COLOR_PANEL, 10));
        LayoutParams p = new LayoutParams(-1, -2);
        p.bottomMargin = dp(5);
        content.addView(row, p);
        row.setOnClickListener(click);

        FrameLayout imgBox = new FrameLayout(activity);
        imgBox.setBackground(rounded(COLOR_BACKGROUND, 8));
        row.addView(imgBox, new LinearLayout.LayoutParams(dp(38), dp(38)));
        ImageView iv = itemImage(imageName, 38);
        imgBox.addView(iv, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout names = new LinearLayout(activity);
        names.setOrientation(VERTICAL);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, -2, 1f);
        np.leftMargin = dp(10);
        row.addView(names, np);
        TextView t = text(title, 13, COLOR_TEXT, false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        names.addView(t);
        TextView s = text(subtitle, 10, COLOR_MUTED, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        names.addView(s);
        row.addView(text(right, 13, rightColor, true));
    }

    private void addButton(String label, OnClickListener l) {
        TextView b = text(label, 12, Color.WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setBackground(rounded(COLOR_ACCENT, 9));
        b.setOnClickListener(l);
        content.addView(b, new LayoutParams(-1, -2));
    }

    // ------------------------------------------------------------------ item images (CraftersGPT rendering URL)

    private ImageView itemImage(String name, int sizeDp) {
        ImageView iv = new ImageView(activity);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(sizeDp > 50 ? 6 : 3), dp(sizeDp > 50 ? 6 : 3), dp(sizeDp > 50 ? 6 : 3), dp(sizeDp > 50 ? 6 : 3));
        final String url = IMAGE_URL + enc(name);
        Bitmap cached = imageCache.get(url);
        if (cached != null) { setPixelBitmap(iv, cached); return iv; }
        iv.setBackground(rounded(COLOR_PANEL_ALT, 8)); // placeholder tile while loading / when no picture exists
        if (imageMisses.contains(url)) return iv;
        iv.setTag(url);
        client.newCall(new Request.Builder().url(url).build()).enqueue(new Callback() {
            @Override public void onFailure(Call c, IOException e) {}
            @Override public void onResponse(Call c, Response response) {
                try (Response r = response) {
                    if (!r.isSuccessful() || r.body() == null) { synchronized (imageMisses) { imageMisses.add(url); } return; }
                    byte[] bytes = r.body().bytes();
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                    int sample = 1;
                    while (o.outWidth / sample > 256) sample *= 2;
                    o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                    if (bmp == null) return;
                    imageCache.put(url, bmp);
                    runOnUi(() -> { if (url.equals(iv.getTag())) { iv.setBackground(null); setPixelBitmap(iv, bmp); } });
                } catch (Exception ignored) {}
            }
        });
        return iv;
    }

    private void setPixelBitmap(ImageView iv, Bitmap bmp) {
        BitmapDrawable d = new BitmapDrawable(getResources(), bmp);
        d.setFilterBitmap(false); // keep pixel art crisp
        iv.setBackground(null);
        iv.setImageDrawable(d);
    }

    // ------------------------------------------------------------------ networking

    private interface Ok { void run(JSONObject json); }
    private interface Fail { void run(String message); }

    private void get(String path, int token, Ok ok, Fail fail) {
        if (activeCall != null) activeCall.cancel();
        Call call = client.newCall(new Request.Builder().url(API_BASE + path).build());
        activeCall = call;
        call.enqueue(new Callback() {
            @Override public void onFailure(Call c, IOException e) {
                if (c.isCanceled()) return;
                runOnUi(() -> { if (token == requestToken) fail.run("Network error: " + (e.getMessage() == null ? "unknown" : e.getMessage())); });
            }
            @Override public void onResponse(Call c, Response response) {
                try (Response r = response) {
                    String body = r.body() == null ? "" : r.body().string();
                    if (!r.isSuccessful()) {
                        runOnUi(() -> { if (token == requestToken) fail.run("HTTP " + r.code()); });
                        return;
                    }
                    JSONObject json = new JSONObject(body);
                    runOnUi(() -> { if (token == requestToken) ok.run(json); });
                } catch (Exception e) {
                    runOnUi(() -> { if (token == requestToken) fail.run("Bad response from server"); });
                }
            }
        });
    }

    // ------------------------------------------------------------------ helpers

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20"); } catch (Exception e) { return s; }
    }

    private String auctionName(JSONObject a) {
        String n = a.optString("itemName", "");
        if (!n.isEmpty()) return n;
        return humanize(a.optString("itemId", "Unknown item"));
    }

    private double currentPrice(JSONObject a) {
        if ("BIN".equalsIgnoreCase(a.optString("type"))) return a.optDouble("startingPrice", 0);
        double bid = a.optDouble("highestBidAmount", 0);
        return bid > 0 ? bid : a.optDouble("startingPrice", 0);
    }

    private static String humanize(String s) {
        String spaced = s.replace('_', ' ').replaceAll("([a-z0-9])([A-Z])", "$1 $2").trim();
        boolean allCaps = spaced.equals(spaced.toUpperCase(Locale.ROOT));
        StringBuilder sb = new StringBuilder();
        for (String w : spaced.split(" ")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            String rest = w.substring(1);
            sb.append(Character.toUpperCase(w.charAt(0))).append(allCaps ? rest.toLowerCase(Locale.ROOT) : rest);
        }
        return sb.toString();
    }

    private static String valueText(Object o) {
        if (o == null || o == JSONObject.NULL) return "–";
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            return new DecimalFormat("#,##0.##").format(d);
        }
        return String.valueOf(o);
    }

    private static String coins(double v) { return new DecimalFormat("#,##0.##").format(v) + " coins"; }

    private static String shortCoins(double v) {
        if (v >= 1_000_000_000d) return new DecimalFormat("0.##").format(v / 1_000_000_000d) + "B";
        if (v >= 1_000_000d) return new DecimalFormat("0.##").format(v / 1_000_000d) + "M";
        if (v >= 10_000d) return new DecimalFormat("0.#").format(v / 1_000d) + "K";
        return new DecimalFormat("#,##0.##").format(v);
    }

    private static long parseTime(Object o) {
        try {
            if (o instanceof Number) {
                long v = ((Number) o).longValue();
                return v < 100_000_000_000L ? v * 1000L : v;
            }
            if (o == null || o == JSONObject.NULL) return -1;
            String s = String.valueOf(o).trim();
            if (s.matches("\\d+")) {
                long v = Long.parseLong(s);
                return v < 100_000_000_000L ? v * 1000L : v;
            }
            s = s.replaceAll("\\.\\d+", "").replace("Z", "");
            if (s.length() > 19) s = s.substring(0, 19);
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(s).getTime();
        } catch (Exception e) {
            return -1;
        }
    }

    private static String remaining(long ms) {
        if (ms <= 0) return "Ending";
        long s = ms / 1000, d = s / 86400, h = (s % 86400) / 3600, m = (s % 3600) / 60;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        return Math.max(1, m) + "m";
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private void addInfo(String s) {
        TextView t = text(s, 12, COLOR_MUTED, false);
        t.setPadding(dp(6), dp(10), dp(6), dp(10));
        content.addView(t);
    }

    private void setStatus(String s) { if (statusView != null) statusView.setText(s); }

    private void runOnUi(Runnable r) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(r);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
