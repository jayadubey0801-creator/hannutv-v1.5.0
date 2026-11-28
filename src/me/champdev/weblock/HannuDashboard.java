package me.champdev.weblock;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Live Firebase Realtime Database Dashboard Controller for HANNUTV:
 * - Reads /dashboard.json from https://hannutv-54545-default-rtdb.firebaseio.com/dashboard.json
 * - Controls "HANNUTV Trend" and "Top 10" rows directly from Firebase (no APK rebuild needed)
 * - Supports Movies, Web Series / Serials, Anime, and Live IPTV channels in the same rows
 * - Auto-resolves missing posters, IMDb IDs, years & ratings from Cinemeta if admin enters only a title name!
 */
final class HannuDashboard {
    private static final String TAG = "HannuDashboard";
    static final String FIREBASE_URL = "https://hannutv-54545-default-rtdb.firebaseio.com/dashboard.json";
    private static final String PREF_CACHE = "hannuDashJson";
    private static final long CACHE_TTL_MS = 60_000L;   // refresh from Firebase every 60s when browsing Home

    private static final ExecutorService pool = Executors.newCachedThreadPool();
    private static final Map<String, JSONObject> metaCache = new ConcurrentHashMap<>();

    private static volatile Config memCache;
    private static volatile long fetchedAt;

    static final class Item {
        String name = "";
        String type = "movie";   // movie | series | anime | iptv | web
        String id = "";          // IMDb id (tt...) optional - auto-resolved from name if blank
        String tmdb = "";
        String poster = "";      // optional - auto-resolved if blank
        String year = "";
        String rating = "";
        String url = "";         // direct stream (.m3u8/.mp4) for iptv, or webpage URL for web
        String badge = "";       // optional pill e.g. "NEW", "LIVE", "4K", "SERIAL"
        boolean anime;
        boolean ads = true;      // per-item Ads ON/OFF controlled from Admin Panel

        boolean isIptv() {
            return "iptv".equals(type) || "live".equals(type) || "stream".equals(type);
        }

        boolean isDirectVideo() {
            if ("gdrive".equals(type) || "drive".equals(type) || "direct".equals(type) || "video".equals(type)) return true;
            if (!url.isEmpty() && url.startsWith("http") && !isWeb() && !isIptv()) return true;
            return false;
        }

        boolean isWeb() {
            return "web".equals(type);
        }

        String catalogType() {
            return ("series".equals(type) || "serial".equals(type) || "tv".equals(type) || "show".equals(type) || "anime".equals(type))
                ? "series" : "movie";
        }
    }

    static final class Config {
        boolean enabled = true;
        String trendTitle = "HANNUTV Trend";
        String top10Title = "Top 10";
        final List<Item> trend = new ArrayList<>();
        final List<Item> top10 = new ArrayList<>();

        boolean hasContent() {
            return enabled && (!trend.isEmpty() || !top10.isEmpty());
        }
    }

    static void invalidate() {
        fetchedAt = 0L;
    }

    /** Returns last cached dashboard config immediately (memory -> SharedPreferences), or null if never fetched. */
    static Config cached() {
        if (memCache != null) return memCache;
        String raw = App.prefs.getString(PREF_CACHE, "");
        if (raw == null || !raw.trim().startsWith("{")) return null;
        Config c = parse(raw);
        if (c != null) memCache = c;
        return c;
    }

    /** Fetches fresh /dashboard.json from Firebase RTDB and resolves any missing posters/IDs in background. */
    static void fetchAsync(Consumer<Config> onReady) {
        long now = System.currentTimeMillis();
        if (memCache != null && (now - fetchedAt) < CACHE_TTL_MS) {
            App.main.post(() -> onReady.accept(memCache));
            return;
        }
        pool.execute(() -> {
            String raw = httpGet(FIREBASE_URL);
            if (raw == null || !raw.trim().startsWith("{")) return;
            Config cfg = parse(raw);
            if (cfg == null) return;
            enrichAll(cfg);
            memCache = cfg;
            fetchedAt = System.currentTimeMillis();
            try {
                App.prefs.edit().putString(PREF_CACHE, serialize(cfg)).apply();
            } catch (Throwable ignored) { }
            App.main.post(() -> onReady.accept(cfg));
        });
    }

    /** Renders "HANNUTV Trend" and "Top 10" rows inside the Home dashboard slot. */
    static void renderInto(Home home, LinearLayout slot, Config cfg) {
        if (home == null || slot == null || home.isFinishing()) return;
        slot.removeAllViews();
        if (cfg == null || !cfg.hasContent()) {
            slot.setVisibility(View.GONE);
            return;
        }
        slot.setVisibility(View.VISIBLE);

        if (!cfg.trend.isEmpty()) {
            String tTitle = cfg.trendTitle.isEmpty() ? "HANNUTV Trend" : cfg.trendTitle;
            slot.addView(home.heading(tTitle, "Featured"));
            LinearLayout row = home.row(slot);
            for (int i = 0; i < cfg.trend.size(); i++) {
                row.addView(buildCard(home, cfg.trend.get(i), 0, "trend:" + i));
            }
        }

        if (!cfg.top10.isEmpty()) {
            String topTitle = cfg.top10Title.isEmpty() ? "Top 10" : cfg.top10Title;
            slot.addView(home.heading(topTitle, "HANNUTV Picks"));
            LinearLayout row = home.row(slot);
            int limit = Math.min(10, cfg.top10.size());
            for (int i = 0; i < limit; i++) {
                row.addView(buildCard(home, cfg.top10.get(i), i + 1, "top10:" + (i + 1)));
            }
        }
    }

    private static View buildCard(Home home, Item item, int rank, String tagKey) {
        int w = home.posterW();
        LinearLayout card = new LinearLayout(home);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setLayoutParams(home.cardParams(w, 0));

        FrameLayout art = new FrameLayout(home);
        ImageView img = new ImageView(home);
        boolean logoStyle = item.isIptv() && (item.poster.isEmpty() || item.poster.toLowerCase(Locale.ROOT).endsWith(".png"));
        img.setScaleType(logoStyle ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        if (logoStyle) img.setPadding(home.dp(10), home.dp(10), home.dp(10), home.dp(10));
        art.addView(img, new FrameLayout.LayoutParams(-1, -1));

        TextView letter = home.text(item.name.isEmpty() ? "H" : item.name.substring(0, 1).toUpperCase(Locale.ROOT),
            home.sp(38, 28), 0x66FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        art.addView(letter, new FrameLayout.LayoutParams(-1, -1));

        if (!item.poster.isEmpty() && item.poster.startsWith("http")) {
            home.loadImage(img, item.poster, letter, home.dp(w));
        }

        // Top-left type / custom badge (e.g. LIVE for IPTV, or custom badge like "SERIAL", "NEW", "4K")
        String pillText = !item.badge.isEmpty() ? item.badge
            : item.isIptv() ? "LIVE TV"
            : item.anime ? "ANIME"
            : "series".equals(item.catalogType()) ? "SERIES"
            : "";
        if (!pillText.isEmpty()) {
            TextView pill = home.text(pillText, home.sp(10, 9), Color.WHITE, true);
            pill.setPadding(home.dp(7), home.dp(2.5f), home.dp(7), home.dp(2.5f));
            int pillBg = item.isIptv() ? Home.ACCENT : 0xCC0E0C13;
            pill.setBackground(Home.rounded(pillBg, home.dp(6)));
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            pp.setMargins(home.dp(6), home.dp(6), 0, 0);
            art.addView(pill, pp);
        }

        // Bottom-left Netflix-style Rank Badge (#1 .. #10) for Top 10 row
        if (rank > 0) {
            TextView badge = home.text("#" + rank, home.sp(15, 13), Color.WHITE, true);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setPadding(home.dp(9), home.dp(3), home.dp(9), home.dp(3));
            badge.setBackground(Home.rounded(rank <= 3 ? Home.ACCENT : 0xDD1A1721, home.dp(8)));
            badge.setShadowLayer(home.dp(3), 0, home.dp(1), 0xCC000000);
            FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            rp.setMargins(home.dp(6), 0, 0, home.dp(6));
            art.addView(badge, rp);
        }

        art.setBackground(Home.rounded(item.isIptv() ? Home.CARD_HI : Home.colorFor(item.name), home.dp(10)));
        art.setClipToOutline(true);
        art.setContentDescription(item.name);
        art.setTag("dash:" + tagKey + ":" + item.name);
        home.focusable(art, home.dp(10));
        art.setOnClickListener(v -> openItem(home, item));

        card.addView(art, new LinearLayout.LayoutParams(-1, home.dp(w * 3 / 2)));

        TextView name = home.text(item.name, 12, Home.TEXT, false);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(home.dp(2), home.u(8, 6), home.dp(2), 0);
        card.addView(name);

        String sub = item.isIptv() ? "Live Channel"
            : (item.year.isEmpty() ? "" : item.year)
              + (item.rating.isEmpty() ? "" : (item.year.isEmpty() ? "" : "    ") + "\u2605 " + item.rating);
        TextView subView = home.text(sub, home.sp(11, 10), Home.MUTED, false);
        subView.setSingleLine();
        subView.setEllipsize(TextUtils.TruncateAt.END);
        subView.setPadding(home.dp(2), home.dp(1), home.dp(2), 0);
        card.addView(subView);

        if (home.firstCard == null) home.firstCard = art;
        return card;
    }

    private static void launchMaybeWithAd(Home home, Intent next, boolean wantAds) {
        if (wantAds && HannuConfig.adsEnabled()) {
            AdActivity.launch(home, next);
        } else {
            home.startActivity(next);
        }
    }

    /** Converts Google Drive share links into direct playable stream URLs. */
    private static String resolvePlayableUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String u = rawUrl.trim();
        if (u.contains("drive.google.com") || u.contains("docs.google.com")) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("/d/([a-zA-Z0-9_-]{15,})|[?&]id=([a-zA-Z0-9_-]{15,})").matcher(u);
            if (m.find()) {
                String fid = m.group(1) != null ? m.group(1) : m.group(2);
                return "https://drive.usercontent.google.com/download?id=" + fid + "&export=download&confirm=t";
            }
        }
        return u;
    }

    private static void openItem(Home home, Item item) {
        if (item.isIptv()) {
            String streamUrl = "";
            String title = item.name.isEmpty() ? "HANNUTV Live" : item.name;
            Iptv.Channel match = null;

            if (!item.url.isEmpty() && item.url.startsWith("http")) {
                streamUrl = item.url.trim();
            } else {
                match = !item.url.isEmpty() ? findIptvChannel(item.url) : null;
                if (match == null) match = findIptvChannel(item.name);
                if (match != null && match.url != null) {
                    if (item.name.isEmpty() && match.name != null) title = match.name;
                    streamUrl = match.url.trim();
                }
            }

            if (streamUrl.startsWith("http")) {
                boolean isDash = streamUrl.toLowerCase(Locale.ROOT).contains(".mpd");
                Intent play = PlayerActivity.open(home, streamUrl, isDash, new HashMap<>(), new ArrayList<>(), title)
                    .putExtra("mime", "")
                    .putExtra("channel", streamUrl);
                launchMaybeWithAd(home, play, item.ads);
                return;
            }
            if (match != null) {
                Iptv.play(home, match);
            } else {
                Toast.makeText(home, "Channel not available right now", Toast.LENGTH_SHORT).show();
            }
            return;
        }

        // Direct Video / Google Drive Movie -> plays in native HANNUTV Player with per-item Ads ON/OFF!
        if (item.isDirectVideo() && !item.url.isEmpty()) {
            String playUrl = resolvePlayableUrl(item.url);
            boolean isDash = playUrl.toLowerCase(Locale.ROOT).contains(".mpd");
            Intent play = PlayerActivity.open(home, playUrl, isDash, new HashMap<>(), new ArrayList<>(),
                    item.name.isEmpty() ? "HANNUTV" : item.name)
                .putExtra("mime", "");
            launchMaybeWithAd(home, play, item.ads);
            return;
        }

        if (item.isWeb() && !item.url.isEmpty()) {
            Intent web = WebActivity.open(home, "HANNUTV", item.url, item.url).putExtra("name", item.name);
            launchMaybeWithAd(home, web, item.ads);
            return;
        }

        // Movie / Series / Serial / Anime -> open TitleActivity with per-item adsEnabled flag
        if (!item.id.isEmpty()) {
            openAsTitle(home, item);
            return;
        }

        // If IMDb ID wasn't cached yet, resolve on the fly so tap ALWAYS works
        Toast.makeText(home, "Opening " + item.name + "...", Toast.LENGTH_SHORT).show();
        pool.execute(() -> {
            enrichItem(item);
            App.main.post(() -> {
                if (home.isFinishing()) return;
                if (!item.id.isEmpty()) {
                    openAsTitle(home, item);
                } else {
                    // Fallback: open SearchActivity pre-filled with the show name
                    try {
                        home.startActivity(new Intent(home, SearchActivity.class).putExtra("q", item.name));
                    } catch (Throwable ignored) { }
                }
            });
        });
    }

    private static void openAsTitle(Home home, Item item) {
        Intent in = new Intent(home, TitleActivity.class)
            .putExtra("id", item.id)
            .putExtra("type", item.catalogType())
            .putExtra("name", item.name)
            .putExtra("year", item.year)
            .putExtra("poster", item.poster)
            .putExtra("anime", item.anime)
            .putExtra("tmdb", item.tmdb)
            .putExtra("adsEnabled", item.ads);
        home.startActivity(in);
    }

    private static Iptv.Channel findIptvChannel(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        String q = name.trim().toLowerCase(Locale.ROOT);
        String qBase = q.replaceAll("\\s*\\([^)]*\\)", "").trim();
        List<Iptv.Channel> all = Iptv.all();
        if (all == null) return null;
        Iptv.Channel partial = null;
        Iptv.Channel loose = null;
        for (Iptv.Channel c : all) {
            if (c.name == null) continue;
            String cn = c.name.trim().toLowerCase(Locale.ROOT);
            if (cn.equals(q)) return c;
            if (partial == null && (cn.contains(q) || q.contains(cn))) partial = c;
            if (loose == null && !qBase.isEmpty()) {
                String cnBase = cn.replaceAll("\\s*\\([^)]*\\)", "").trim();
                if (cnBase.equals(qBase) || cnBase.contains(qBase)) loose = c;
            }
        }
        return partial != null ? partial : loose;
    }

    // ==================== PARSING (SUPPORTS BOTH JSON ARRAYS & FIREBASE OBJECT MAPS) ====================

    private static Config parse(String raw) {
        try {
            JSONObject root = new JSONObject(raw);
            Config cfg = new Config();
            cfg.enabled = root.optBoolean("enabled", true);
            cfg.trendTitle = root.optString("trendTitle", "HANNUTV Trend").trim();
            cfg.top10Title = root.optString("top10Title", "Top 10").trim();
            parseList(root.opt("trend"), cfg.trend);
            parseList(root.opt("top10"), cfg.top10);
            return cfg;
        } catch (Throwable e) {
            Log.w(TAG, "parse dashboard failed", e);
            return null;
        }
    }

    private static void parseList(Object node, List<Item> out) {
        if (node == null || node == JSONObject.NULL) return;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) {
                    Item it = parseItem(o);
                    if (it != null) out.add(it);
                }
            }
        } else if (node instanceof JSONObject) {
            JSONObject map = (JSONObject) node;
            List<String> keys = new ArrayList<>();
            for (Iterator<String> it = map.keys(); it.hasNext(); ) keys.add(it.next());
            Collections.sort(keys, (a, b) -> {
                Integer na = leadingInt(a), nb = leadingInt(b);
                if (na != null && nb != null && !na.equals(nb)) return Integer.compare(na, nb);
                return a.compareToIgnoreCase(b);
            });
            for (String k : keys) {
                JSONObject o = map.optJSONObject(k);
                if (o != null) {
                    Item it = parseItem(o);
                    if (it != null) out.add(it);
                }
            }
        }
    }

    private static Integer leadingInt(String s) {
        if (s == null) return null;
        String digits = s.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return null;
        try { return Integer.parseInt(digits); } catch (NumberFormatException e) { return null; }
    }

    private static Item parseItem(JSONObject o) {
        if (o.has("enabled") && !o.optBoolean("enabled", true)) return null;
        Item it = new Item();
        it.name = o.optString("name", o.optString("title", "")).trim();
        it.type = o.optString("type", "movie").trim().toLowerCase(Locale.ROOT);
        String rawId = o.optString("imdb", o.optString("id", "")).trim();
        java.util.regex.Matcher im = java.util.regex.Pattern.compile("tt\\d+").matcher(rawId);
        it.id = im.find() ? im.group() : rawId;
        it.tmdb = o.optString("tmdb", "").trim();
        it.poster = o.optString("poster", o.optString("image", o.optString("logo", ""))).trim();
        it.year = o.optString("year", "").trim();
        it.rating = o.optString("rating", "").trim();
        it.url = o.optString("url", o.optString("stream", "")).trim();
        it.badge = o.optString("badge", "").trim();
        it.anime = o.optBoolean("anime", "anime".equals(it.type));
        it.ads = o.optBoolean("ads", true);
        if (it.name.isEmpty() && it.id.isEmpty()) return null;
        return it;
    }

    // ==================== AUTO-ENRICH FROM CINEMETA (POSTER, IMDB ID, YEAR, RATING) ====================

    private static void enrichAll(Config cfg) {
        for (Item it : cfg.trend) enrichItem(it);
        for (Item it : cfg.top10) enrichItem(it);
    }

    private static void enrichItem(Item it) {
        if (it.isIptv()) {
            if (it.poster.isEmpty()) {
                Iptv.Channel c = (!it.url.isEmpty() && !it.url.startsWith("http")) ? findIptvChannel(it.url) : null;
                if (c == null) c = findIptvChannel(it.name);
                if (c != null && c.logo != null && c.logo.startsWith("http")) it.poster = c.logo;
            }
            return;
        }
        if (it.isWeb() || (it.isDirectVideo() && !it.poster.isEmpty())) return;

        // Already has IMDb ID and Poster -> nothing to look up
        if (!it.id.isEmpty() && !it.poster.isEmpty() && !it.name.isEmpty()) return;

        String ctype = it.catalogType();
        String cacheKey = ctype + "|" + (it.id.isEmpty() ? it.name.toLowerCase(Locale.ROOT) : it.id);
        JSONObject meta = metaCache.get(cacheKey);

        if (meta == null) {
            try {
                if (!it.id.isEmpty()) {
                    String raw = httpGet("https://v3-cinemeta.strem.io/meta/" + ctype + "/" + URLEncoder.encode(it.id, "UTF-8") + ".json");
                    if (raw != null && raw.trim().startsWith("{")) {
                        meta = new JSONObject(raw).optJSONObject("meta");
                    }
                } else if (!it.name.isEmpty()) {
                    String q = URLEncoder.encode(it.name, "UTF-8").replace("+", "%20");
                    String raw = httpGet("https://v3-cinemeta.strem.io/catalog/" + ctype + "/top/search=" + q + ".json");
                    if (raw != null && raw.trim().startsWith("{")) {
                        JSONArray metas = new JSONObject(raw).optJSONArray("metas");
                        if (metas != null && metas.length() > 0) meta = metas.optJSONObject(0);
                    }
                }
                if (meta != null) metaCache.put(cacheKey, meta);
            } catch (Throwable ignored) { }
        }

        if (meta != null) {
            if (it.id.isEmpty()) it.id = meta.optString("id", "").trim();
            if (it.name.isEmpty()) it.name = meta.optString("name", "").trim();
            if (it.poster.isEmpty()) it.poster = meta.optString("poster", "").trim();
            if (it.year.isEmpty()) {
                String rel = meta.optString("releaseInfo", meta.optString("year", "")).trim();
                if (rel.length() >= 4) it.year = rel.substring(0, 4);
            }
            if (it.rating.isEmpty()) it.rating = meta.optString("imdbRating", "").trim();
        }
    }

    private static String serialize(Config cfg) throws Exception {
        JSONObject o = new JSONObject();
        o.put("enabled", cfg.enabled);
        o.put("trendTitle", cfg.trendTitle);
        o.put("top10Title", cfg.top10Title);
        o.put("trend", toArray(cfg.trend));
        o.put("top10", toArray(cfg.top10));
        return o.toString();
    }

    private static JSONArray toArray(List<Item> list) throws Exception {
        JSONArray a = new JSONArray();
        for (Item it : list) {
            a.put(new JSONObject()
                .put("name", it.name)
                .put("type", it.type)
                .put("imdb", it.id)
                .put("tmdb", it.tmdb)
                .put("poster", it.poster)
                .put("year", it.year)
                .put("rating", it.rating)
                .put("url", it.url)
                .put("badge", it.badge)
                .put("anime", it.anime)
                .put("ads", it.ads));
        }
        return a;
    }

    private static String httpGet(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
