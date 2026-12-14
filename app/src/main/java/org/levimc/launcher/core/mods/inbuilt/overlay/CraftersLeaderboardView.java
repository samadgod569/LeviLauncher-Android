package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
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

import java.io.IOException;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * CraftersMC Leaderboard tab for the in-game mod menu.
 * Talks to the cmc-all-in-one Express server:
 *   /api/categories, /api/category/:cat, /api/username/search, /api/player/:name/ranks, /avatar/:name
 */
public final class CraftersLeaderboardView extends LinearLayout {
    // >>> Set this to the public address of your cmc-all-in-one server (no trailing slash) <<<
    private static final String BASE_URL = "https://YOUR-SERVER-DOMAIN";
    private static final int PAGE_SIZE = 50;
    // totalPlaytime / playtime.* unit coming from the API. 1000 = seconds, 1 = milliseconds.
    private static final long PLAYTIME_UNIT_MS = 1000L;

    private static final int COLOR_BACKGROUND = Color.rgb(20, 22, 26);
    private static final int COLOR_PANEL = Color.rgb(31, 34, 40);
    private static final int COLOR_PANEL_ALT = Color.rgb(38, 42, 49);
    private static final int COLOR_TEXT = Color.rgb(239, 242, 247);
    private static final int COLOR_MUTED = Color.rgb(160, 169, 181);
    private static final int COLOR_ACCENT = Color.rgb(116, 175, 132);
    private static final int COLOR_GOLD = Color.rgb(240, 192, 64);
    private static final int COLOR_SILVER = Color.rgb(200, 205, 214);
    private static final int COLOR_BRONZE = Color.rgb(205, 127, 80);

    private enum Mode { CATEGORIES, PLAYERS }

    private final Activity activity;
    private final OkHttpClient client;
    private final LruCache<String, Bitmap> avatarCache = new LruCache<>(120);

    private final TextView statusView;
    private final TextView backButton;
    private final LinearLayout tabs;
    private final TextView tabCategories;
    private final TextView tabPlayers;
    private final EditText searchInput;
    private final ScrollView scrollView;
    private final LinearLayout content;

    private Mode mode = Mode.CATEGORIES;
    private final List<String[]> categories = new ArrayList<>(); // {category, order, players}
    private boolean categoriesLoaded;
    private boolean categoriesLoading;

    // navigation state: 0 = home, 1 = category page, 2 = player page
    private int screen = 0;
    private String openCategory;
    private int categoryPage;
    private int categoryTotalPages;
    private LinearLayout categoryRows;
    private TextView loadMoreButton;
    private Call activeCall;
    private int requestToken;
    private boolean started;

    public CraftersLeaderboardView(Activity activity) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);
        setPadding(dp(12), dp(10), dp(12), dp(10));
        setBackgroundColor(COLOR_BACKGROUND);

        client = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build();

        // header: back + status
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        addView(header, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        backButton = new TextView(activity);
        backButton.setText("‹ Back");
        backButton.setTextColor(COLOR_ACCENT);
        backButton.setTextSize(12);
        backButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        backButton.setPadding(dp(8), dp(5), dp(12), dp(5));
        backButton.setVisibility(GONE);
        backButton.setOnClickListener(v -> goBack());
        header.addView(backButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusView = new TextView(activity);
        statusView.setTextColor(COLOR_MUTED);
        statusView.setTextSize(11);
        statusView.setPadding(dp(4), dp(2), dp(4), dp(8));
        statusView.setText("CraftersMC leaderboards");
        header.addView(statusView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // tabs
        tabs = new LinearLayout(activity);
        tabs.setOrientation(HORIZONTAL);
        LayoutParams tabsParams = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabsParams.bottomMargin = dp(8);
        addView(tabs, tabsParams);
        tabCategories = makeTab("Categories", Mode.CATEGORIES);
        tabPlayers = makeTab("Players", Mode.PLAYERS);

        // search
        LinearLayout searchBox = new LinearLayout(activity);
        searchBox.setOrientation(HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(8), dp(2), dp(8), dp(2));
        searchBox.setBackground(rounded(COLOR_PANEL, 12));
        LayoutParams searchParams = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchParams.bottomMargin = dp(8);
        addView(searchBox, searchParams);

        searchInput = new EditText(activity);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(14);
        searchInput.setTextColor(COLOR_TEXT);
        searchInput.setHintTextColor(COLOR_MUTED);
        searchInput.setBackgroundColor(Color.TRANSPARENT);
        searchInput.setPadding(dp(5), dp(8), dp(5), dp(8));
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBox.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (screen != 0) return;
                if (mode == Mode.CATEGORIES) renderCategoryList();
            }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH && mode == Mode.PLAYERS) {
                runPlayerSearch();
                return true;
            }
            return false;
        });

        scrollView = new ScrollView(activity);
        scrollView.setFillViewport(true);
        content = new LinearLayout(activity);
        content.setOrientation(VERTICAL);
        content.setPadding(dp(2), dp(2), dp(2), dp(10));
        scrollView.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(scrollView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        applyMode();
    }

    // ---------------------------------------------------------------- lifecycle (same contract as CraftersGptChatView)

    public void attachTo(FrameLayout container) {
        ViewGroup parent = (ViewGroup) getParent();
        if (parent != null) parent.removeView(this);
        container.removeAllViews();
        container.addView(this, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Called when the section becomes visible. */
    public void start() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!started) {
            started = true;
            loadCategories();
        } else if (!categoriesLoaded && !categoriesLoading) {
            loadCategories();
        }
    }

    /** Called when the section is hidden / the menu closes. */
    public void stop() {
        requestToken++;
        if (activeCall != null) activeCall.cancel();
        activeCall = null;
        categoriesLoading = false;
    }

    // ---------------------------------------------------------------- tabs / navigation

    private TextView makeTab(String label, Mode target) {
        TextView tab = new TextView(activity);
        tab.setText(label);
        tab.setTextSize(12);
        tab.setGravity(Gravity.CENTER);
        tab.setPadding(dp(14), dp(8), dp(14), dp(8));
        tab.setOnClickListener(v -> {
            if (mode == target && screen == 0) return;
            mode = target;
            screen = 0;
            searchInput.setText("");
            applyMode();
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.rightMargin = dp(6);
        tabs.addView(tab, p);
        return tab;
    }

    private void applyMode() {
        stylizeTab(tabCategories, mode == Mode.CATEGORIES);
        stylizeTab(tabPlayers, mode == Mode.PLAYERS);
        backButton.setVisibility(GONE);
        tabs.setVisibility(VISIBLE);
        ((View) searchInput.getParent()).setVisibility(VISIBLE);
        if (mode == Mode.CATEGORIES) {
            searchInput.setHint("Filter categories (e.g. networkExp, collection)");
            setStatus(categoriesLoaded ? categories.size() + " categories" : "CraftersMC leaderboards");
            renderCategoryList();
        } else {
            searchInput.setHint("Search a username, press search");
            setStatus("Find a player to see their ranks");
            content.removeAllViews();
            addInfo("Type a username above and press search.");
        }
    }

    private void stylizeTab(TextView tab, boolean active) {
        tab.setTextColor(active ? Color.WHITE : COLOR_MUTED);
        tab.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
        tab.setBackground(rounded(active ? COLOR_ACCENT : COLOR_PANEL, 9));
    }

    private void goBack() {
        requestToken++;
        if (activeCall != null) activeCall.cancel();
        screen = 0;
        applyMode();
    }

    private void enterDetail() {
        tabs.setVisibility(GONE);
        ((View) searchInput.getParent()).setVisibility(GONE);
        backButton.setVisibility(VISIBLE);
    }

    // ---------------------------------------------------------------- categories

    private void loadCategories() {
        categoriesLoading = true;
        setStatus("Loading categories...");
        final int token = ++requestToken;
        get("/api/categories", token, json -> {
            categories.clear();
            JSONArray arr = json.optJSONArray("categories");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    categories.add(new String[]{o.optString("category"), o.optString("order", "desc"),
                            String.valueOf(o.optInt("players", 0))});
                }
            }
            categoriesLoaded = true;
            categoriesLoading = false;
            if (screen == 0 && mode == Mode.CATEGORIES) applyMode();
        }, err -> {
            categoriesLoading = false;
            setStatus("Couldn't load categories. Reopen the tab to retry.");
            if (screen == 0 && mode == Mode.CATEGORIES) {
                content.removeAllViews();
                addInfo(err);
            }
        });
    }

    private void renderCategoryList() {
        content.removeAllViews();
        if (!categoriesLoaded) {
            addInfo(categoriesLoading ? "Loading..." : "Not loaded yet.");
            return;
        }
        String q = searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (String[] c : categories) {
            if (!q.isEmpty() && !c[0].toLowerCase(Locale.ROOT).contains(q)) continue;
            if (++shown > 300) break;
            addCategoryRow(c);
        }
        if (shown == 0) addInfo("No categories match \"" + q + "\".");
    }

    private void addCategoryRow(String[] c) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(11), dp(10), dp(11), dp(10));
        row.setBackground(rounded(COLOR_PANEL, 10));
        LayoutParams p = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(6);
        content.addView(row, p);

        TextView name = text(prettyCategory(c[0]), 13, COLOR_TEXT, false);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String meta = c[2] + " players" + ("asc".equals(c[1]) ? " · lower is better" : "");
        TextView count = text(meta, 10, COLOR_MUTED, false);
        row.addView(count);

        row.setOnClickListener(v -> openCategory(c[0]));
    }

    // ---------------------------------------------------------------- category page

    private void openCategory(String category) {
        screen = 1;
        openCategory = category;
        categoryPage = 0;
        categoryTotalPages = 1;
        enterDetail();
        content.removeAllViews();
        setStatus(prettyCategory(category));

        TextView title = text(prettyCategory(category), 16, COLOR_TEXT, true);
        title.setPadding(dp(4), 0, dp(4), dp(2));
        content.addView(title);
        TextView raw = text(category, 10, COLOR_MUTED, false);
        raw.setPadding(dp(4), 0, dp(4), dp(8));
        content.addView(raw);

        categoryRows = new LinearLayout(activity);
        categoryRows.setOrientation(VERTICAL);
        content.addView(categoryRows, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        loadMoreButton = text("Load more", 12, Color.WHITE, true);
        loadMoreButton.setGravity(Gravity.CENTER);
        loadMoreButton.setPadding(dp(14), dp(10), dp(14), dp(10));
        loadMoreButton.setBackground(rounded(COLOR_ACCENT, 9));
        loadMoreButton.setOnClickListener(v -> loadCategoryPage());
        LayoutParams mp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = dp(4);
        content.addView(loadMoreButton, mp);
        loadMoreButton.setVisibility(GONE);

        scrollView.post(() -> scrollView.scrollTo(0, 0));
        loadCategoryPage();
    }

    private void loadCategoryPage() {
        if (openCategory == null) return;
        final String category = openCategory;
        final int nextPage = categoryPage + 1;
        loadMoreButton.setEnabled(false);
        loadMoreButton.setText("Loading...");
        final int token = ++requestToken;
        String path = "/api/category/" + encodeSegment(category) + "?page=" + nextPage + "&limit=" + PAGE_SIZE;
        get(path, token, json -> {
            if (!category.equals(openCategory) || screen != 1) return;
            categoryPage = json.optInt("page", nextPage);
            categoryTotalPages = json.optInt("totalPages", 1);
            boolean asc = "asc".equals(json.optString("order"));
            JSONArray arr = json.optJSONArray("players");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) addPlayerRow(o, category, asc);
                }
            }
            setStatus(prettyCategory(category) + " · " + json.optInt("total", 0) + " players");
            boolean more = categoryPage < categoryTotalPages;
            loadMoreButton.setVisibility(more ? VISIBLE : GONE);
            loadMoreButton.setEnabled(true);
            loadMoreButton.setText("Load more");
            if (categoryPage == 1 && (arr == null || arr.length() == 0)) addInfoTo(categoryRows, "No players on this board yet.");
        }, err -> {
            loadMoreButton.setVisibility(VISIBLE);
            loadMoreButton.setEnabled(true);
            loadMoreButton.setText("Retry");
            setStatus(err);
        });
    }

    private void addPlayerRow(JSONObject o, String category, boolean asc) {
        int rank = o.optInt("rank", 0);
        String name = o.optString("name", "?");
        double value = o.optDouble("value", 0);
        String profile = o.isNull("profile") ? "" : o.optString("profile", "");
        String avatar = o.isNull("avatar") ? null : o.optString("avatar", null);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(7), dp(11), dp(7));
        row.setBackground(rounded(rank > 0 && rank <= 3 ? COLOR_PANEL_ALT : COLOR_PANEL, 10));
        LayoutParams p = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(5);
        categoryRows.addView(row, p);

        TextView rankView = text("#" + rank, 12, rankColor(rank), true);
        rankView.setMinWidth(dp(38));
        row.addView(rankView);

        ImageView face = avatarView(avatar, name, 26);
        row.addView(face, new LinearLayout.LayoutParams(dp(26), dp(26)));

        LinearLayout names = new LinearLayout(activity);
        names.setOrientation(VERTICAL);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        np.leftMargin = dp(9);
        row.addView(names, np);
        names.addView(text(name, 13, COLOR_TEXT, false));
        if (!profile.isEmpty()) names.addView(text(profile, 10, COLOR_MUTED, false));

        row.addView(text(formatValue(category, value), 12, COLOR_ACCENT, true));
        row.setOnClickListener(v -> openPlayer(name));
    }

    // ---------------------------------------------------------------- player search + profile

    private void runPlayerSearch() {
        String q = searchInput.getText().toString().trim();
        if (q.isEmpty()) return;
        content.removeAllViews();
        addInfo("Searching...");
        setStatus("Searching \"" + q + "\"...");
        final int token = ++requestToken;
        get("/api/username/search?q=" + encodeSegment(q) + "&limit=15", token, json -> {
            content.removeAllViews();
            JSONArray arr = json.optJSONArray("matches");
            if (arr == null || arr.length() == 0) {
                addInfo("No player found for \"" + q + "\".");
                setStatus("No results");
                return;
            }
            setStatus(arr.length() + " matches");
            for (int i = 0; i < arr.length(); i++) {
                final String name = arr.optString(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(8), dp(11), dp(8));
                row.setBackground(rounded(COLOR_PANEL, 10));
                LayoutParams p = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                p.bottomMargin = dp(5);
                content.addView(row, p);
                row.addView(avatarView(null, name, 26), new LinearLayout.LayoutParams(dp(26), dp(26)));
                TextView t = text(name, 13, COLOR_TEXT, false);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                tp.leftMargin = dp(9);
                row.addView(t, tp);
                row.setOnClickListener(v -> openPlayer(name));
            }
        }, err -> {
            content.removeAllViews();
            addInfo(err.contains("404") ? "No player found for \"" + q + "\"." : err);
            setStatus("Search failed");
        });
    }

    private void openPlayer(String username) {
        screen = 2;
        enterDetail();
        content.removeAllViews();
        addInfo("Loading " + username + "...");
        setStatus(username);
        final int token = ++requestToken;
        get("/api/player/" + encodeSegment(username) + "/ranks", token, json -> {
            if (screen != 2) return;
            renderPlayer(json);
        }, err -> {
            content.removeAllViews();
            addInfo(err.contains("404") ? "Player not found." : err.contains("409") ? "This player has no data yet." : err);
            setStatus("Couldn't load player");
        });
    }

    private void renderPlayer(JSONObject json) {
        content.removeAllViews();
        String name = json.optString("name", "?");
        setStatus(name + " · " + json.optInt("categories", 0) + " categories");

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setBackground(rounded(COLOR_PANEL, 12));
        LayoutParams cp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.bottomMargin = dp(8);
        content.addView(card, cp);

        String avatar = json.isNull("avatar") ? null : json.optString("avatar", null);
        card.addView(avatarView(avatar, name, 48), new LinearLayout.LayoutParams(dp(48), dp(48)));

        JSONObject d = json.optJSONObject("details");
        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(VERTICAL);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ip.leftMargin = dp(12);
        card.addView(info, ip);
        info.addView(text(name, 16, COLOR_TEXT, true));
        if (d != null) {
            if (!d.isNull("rank")) info.addView(text("Rank: " + d.optString("rank"), 11, COLOR_ACCENT, false));
            info.addView(text("Playtime: " + formatDuration(d.optDouble("totalPlaytime", 0) * PLAYTIME_UNIT_MS), 11, COLOR_MUTED, false));
            info.addView(text("Network EXP: " + formatNumber(d.optDouble("networkExp", 0))
                    + " · Coins: " + formatNumber(d.optDouble("networkCoins", 0)), 11, COLOR_MUTED, false));
            if (!d.isNull("firstLogin")) info.addView(text("First login: " + shortDate(d.opt("firstLogin")), 11, COLOR_MUTED, false));
            JSONArray hist = d.optJSONArray("nameHistory");
            if (hist != null && hist.length() > 1) info.addView(text("Previous names: " + hist.length(), 11, COLOR_MUTED, false));
        }

        JSONObject ranks = json.optJSONObject("ranks");
        if (ranks == null || ranks.length() == 0) {
            addInfo("This player is not on any leaderboard yet.");
            return;
        }
        TextView heading = text("Ranks (best first)", 12, COLOR_MUTED, true);
        heading.setPadding(dp(4), dp(4), dp(4), dp(6));
        content.addView(heading);

        // server already sorts by rank, JSONObject preserves insertion order on Android
        Iterator<String> keys = ranks.keys();
        int count = 0;
        while (keys.hasNext() && count < 80) {
            String cat = keys.next();
            JSONObject r = ranks.optJSONObject(cat);
            if (r == null) continue;
            count++;
            addRankRow(cat, r);
        }
        if (ranks.length() > 80) addInfo("Showing the top 80 of " + ranks.length() + " categories.");
    }

    private void addRankRow(String category, JSONObject r) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(9), dp(11), dp(9));
        row.setBackground(rounded(COLOR_PANEL, 10));
        LayoutParams p = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(5);
        content.addView(row, p);

        int rank = r.optInt("rank", 0);
        TextView rankView = text("#" + rank, 12, rankColor(rank), true);
        rankView.setMinWidth(dp(44));
        row.addView(rankView);

        LinearLayout mid = new LinearLayout(activity);
        mid.setOrientation(VERTICAL);
        row.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mid.addView(text(prettyCategory(category), 12, COLOR_TEXT, false));
        String sub = "of " + r.optInt("total", 0);
        if (!r.isNull("profile")) sub += " · " + r.optString("profile");
        mid.addView(text(sub, 10, COLOR_MUTED, false));

        row.addView(text(formatValue(category, r.optDouble("value", 0)), 12, COLOR_ACCENT, true));
        row.setOnClickListener(v -> openCategory(category));
    }

    // ---------------------------------------------------------------- networking

    private interface Ok { void run(JSONObject json); }
    private interface Fail { void run(String message); }

    private void get(String path, int token, Ok ok, Fail fail) {
        if (activeCall != null) activeCall.cancel();
        Request request = new Request.Builder().url(BASE_URL + path).build();
        Call call = client.newCall(request);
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

    private ImageView avatarView(String avatarPath, String name, int sizeDp) {
        ImageView iv = new ImageView(activity);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackground(rounded(COLOR_BACKGROUND, 5));
        String url;
        if (avatarPath != null && avatarPath.startsWith("http")) url = avatarPath;
        else if (avatarPath != null && avatarPath.startsWith("/")) url = BASE_URL + avatarPath;
        else url = BASE_URL + "/avatar/" + encodeSegment(name);

        Bitmap cached = avatarCache.get(url);
        if (cached != null) { iv.setImageBitmap(cached); return iv; }
        iv.setTag(url);
        client.newCall(new Request.Builder().url(url).build()).enqueue(new Callback() {
            @Override public void onFailure(Call c, IOException e) {}
            @Override public void onResponse(Call c, Response response) {
                try (Response r = response) {
                    if (!r.isSuccessful() || r.body() == null) return;
                    Bitmap bmp = BitmapFactory.decodeStream(r.body().byteStream());
                    if (bmp == null) return;
                    avatarCache.put(url, bmp);
                    runOnUi(() -> { if (url.equals(iv.getTag())) iv.setImageBitmap(bmp); });
                } catch (Exception ignored) {}
            }
        });
        return iv;
    }

    // ---------------------------------------------------------------- formatting helpers

    private static String encodeSegment(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    /** "collection.LAPIS_LAZULI" -> "Collection · Lapis Lazuli", "networkExp" -> "Network Exp" */
    private static String prettyCategory(String cat) {
        if (cat == null) return "";
        String[] parts = cat.split("\\.");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) out.append(" · ");
            out.append(humanize(parts[i]));
        }
        return out.toString();
    }

    private static String humanize(String s) {
        String spaced = s.replace('_', ' ').replaceAll("([a-z0-9])([A-Z])", "$1 $2");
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

    private String formatValue(String category, double v) {
        String c = category == null ? "" : category.toLowerCase(Locale.ROOT);
        if (c.contains("playtime")) return formatDuration(v * PLAYTIME_UNIT_MS);
        return formatNumber(v);
    }

    private static String formatNumber(double v) {
        if (Math.abs(v) >= 1_000_000_000d) return trim(v / 1_000_000_000d) + "B";
        if (Math.abs(v) >= 1_000_000d) return trim(v / 1_000_000d) + "M";
        if (Math.abs(v) >= 100_000d) return trim(v / 1_000d) + "K";
        if (v == Math.floor(v)) return new DecimalFormat("#,###").format((long) v);
        return new DecimalFormat("#,##0.##").format(v);
    }

    private static String trim(double v) {
        return new DecimalFormat("0.##").format(v);
    }

    private static String formatDuration(double ms) {
        long totalSeconds = (long) (ms / 1000d);
        long d = totalSeconds / 86400, h = (totalSeconds % 86400) / 3600, m = (totalSeconds % 3600) / 60;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        return m + "m";
    }

    private static String shortDate(Object value) {
        try {
            long ms;
            if (value instanceof Number) {
                ms = ((Number) value).longValue();
                if (ms < 100_000_000_000L) ms *= 1000L; // seconds -> ms
            } else {
                String s = String.valueOf(value);
                return s.length() >= 10 ? s.substring(0, 10) : s;
            }
            return new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date(ms));
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private static int rankColor(int rank) {
        if (rank == 1) return COLOR_GOLD;
        if (rank == 2) return COLOR_SILVER;
        if (rank == 3) return COLOR_BRONZE;
        return COLOR_MUTED;
    }

    // ---------------------------------------------------------------- tiny view helpers

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private void addInfo(String s) { addInfoTo(content, s); }

    private void addInfoTo(LinearLayout parent, String s) {
        TextView t = text(s, 12, COLOR_MUTED, false);
        t.setPadding(dp(6), dp(10), dp(6), dp(10));
        parent.addView(t);
    }

    private void setStatus(String s) {
        if (statusView != null) statusView.setText(s);
    }

    private void runOnUi(Runnable action) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(action);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
