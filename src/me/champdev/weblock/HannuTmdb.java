package me.champdev.weblock;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Deep TMDB & Social Engine for HANNUTV:
 * - Fetches full movie/series details, circular Cast photos, Recommendations/Similar titles, & Season Episodes
 * - Full Actor Profile & Filmography bottom-sheet (All / Movies / TV Shows 3-column grid, tap any title to open)
 * - Vibrant scene color extractor for real-time YouTube-style Ambient Glow & Background
 * - Smart HANNUTV Share Link generator (opens HANNUTV app directly if installed, else HANNUTV website)
 */
final class HannuTmdb {
    private static final String TOKEN =
        "eyJhbGciOiJIUzI1NiJ9.eyJhdWQiOiIzZDJkOTExNmM5ZGU3MjA5ZWUyNzdiYjhjYzlhZWVkOCIsIm5iZiI6MTc5MDI2OTE4NC42MjksInN1YiI6IjZhYjU1NzAwNzZiMTg1ODU3MGFjNDM4NSIsInNjb3BlcyI6WyJhcGlfcmVhZCJdLCJ2ZXJzaW9uIjoxfQ.xZJX8fowhVhVJsgl-5wOW6Y7ZfUr9Zu_Ey1qMkhnPd0";
    private static final String API = "https://api.themoviedb.org/3";
    private static final String IMG = "https://image.tmdb.org/t/p/";

    private static final Map<String, Details> detailsCache = new ConcurrentHashMap<>();
    private static final Map<String, List<EpItem>> seasonCache = new ConcurrentHashMap<>();
    private static final Map<String, String> imdbCache = new ConcurrentHashMap<>();

    static final class CastMember {
        int id;
        String name = "";
        String character = "";
        String photo = "";
    }

    static final class TitleCard {
        int tmdbId;
        String imdbId = "";
        String mediaType = "movie";   // movie | tv
        String title = "";
        String year = "";
        String rating = "";
        String poster = "";
        String overview = "";
        double popularity;

        boolean isSeries() {
            return "tv".equals(mediaType) || "series".equals(mediaType);
        }
    }

    static final class EpItem {
        int season;
        int number;
        String name = "";
        String overview = "";
        String still = "";
    }

    static final class Details {
        int tmdbId;
        String imdbId = "";
        boolean isSeries;
        String title = "";
        String overview = "";
        String tagline = "";
        String year = "";
        String runtime = "";
        String rating = "";
        String voteText = "";
        String status = "";
        String languages = "";
        String genresText = "";
        String genreIds = "";
        String backdrop = "";
        String poster = "";
        int totalSeasons = 1;
        final List<CastMember> cast = new ArrayList<>();
        final List<TitleCard> related = new ArrayList<>();
    }

    // ==================== HTTP WITH WARP + DIRECT FALLBACK (100% INDIAN ISP SAFE) ====================

    private static String apiGet(String path) {
        String fullUrl = API + path;
        Proxy p = Warp.proxyFor("api.themoviedb.org");
        String res = rawGet(fullUrl, p);
        if (res == null && p != Proxy.NO_PROXY) {
            res = rawGet(fullUrl, Proxy.NO_PROXY);
        }
        return res;
    }

    private static String rawGet(String url, Proxy proxy) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection(proxy);
            c.setConnectTimeout(6500);
            c.setReadTimeout(9500);
            c.setRequestProperty("Authorization", "Bearer " + TOKEN);
            c.setRequestProperty("Accept", "application/json");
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

    // ==================== RESOLVE TMDB ID + FULL DETAILS (CAST, RELATED, SEASONS) ====================

    static int resolveTmdbId(String imdbId, String tmdbStr, String name, boolean isSeries) {
        if (tmdbStr != null && tmdbStr.trim().matches("\\d+")) {
            try {
                int id = Integer.parseInt(tmdbStr.trim());
                if (id > 0) return id;
            } catch (NumberFormatException ignored) { }
        }
        if (imdbId != null && imdbId.trim().startsWith("tt")) {
            try {
                String raw = apiGet("/find/" + URLEncoder.encode(imdbId.trim(), "UTF-8") + "?external_source=imdb_id");
                if (raw != null && raw.trim().startsWith("{")) {
                    JSONObject o = new JSONObject(raw);
                    JSONArray first = isSeries ? o.optJSONArray("tv_results") : o.optJSONArray("movie_results");
                    JSONArray second = isSeries ? o.optJSONArray("movie_results") : o.optJSONArray("tv_results");
                    if (first != null && first.length() > 0) return first.getJSONObject(0).optInt("id", 0);
                    if (second != null && second.length() > 0) return second.getJSONObject(0).optInt("id", 0);
                }
            } catch (Throwable ignored) { }
        }
        if (name != null && !name.trim().isEmpty()) {
            try {
                String clean = Home.cleanDisplayTitle(name)
                    .replaceAll("(?i)\\b(S\\d+\\s*E\\d+|season \\d+|episode \\d+)\\b.*", "")
                    .replaceAll("\\(\\d{4}\\)", "").trim();
                if (!clean.isEmpty()) {
                    String kind = isSeries ? "tv" : "movie";
                    String raw = apiGet("/search/" + kind + "?query=" + URLEncoder.encode(clean, "UTF-8") + "&include_adult=false&language=en-US&page=1");
                    if (raw != null && raw.trim().startsWith("{")) {
                        JSONArray res = new JSONObject(raw).optJSONArray("results");
                        if (res != null && res.length() > 0) return res.getJSONObject(0).optInt("id", 0);
                    }
                    // Fallback to multi search if type mismatch
                    String raw2 = apiGet("/search/multi?query=" + URLEncoder.encode(clean, "UTF-8") + "&include_adult=false&language=en-US&page=1");
                    if (raw2 != null && raw2.trim().startsWith("{")) {
                        JSONArray res = new JSONObject(raw2).optJSONArray("results");
                        for (int i = 0; res != null && i < res.length(); i++) {
                            JSONObject r = res.optJSONObject(i);
                            if (r == null) continue;
                            String mt = r.optString("media_type", "");
                            if ("movie".equals(mt) || "tv".equals(mt)) return r.optInt("id", 0);
                        }
                    }
                }
            } catch (Throwable ignored) { }
        }
        return 0;
    }

    static Details fetchFullDetails(String imdbId, String tmdbStr, String name, boolean isSeries) {
        int id = resolveTmdbId(imdbId, tmdbStr, name, isSeries);
        if (id <= 0) return null;
        String kind = isSeries ? "tv" : "movie";
        String key = kind + ":" + id;
        Details hit = detailsCache.get(key);
        if (hit != null) return hit;

        String raw = apiGet("/" + kind + "/" + id + "?language=en-US&append_to_response=credits,recommendations,similar,external_ids");
        if ((raw == null || !raw.trim().startsWith("{")) && !isSeries) {
            // Maybe it was actually a TV show
            raw = apiGet("/tv/" + id + "?language=en-US&append_to_response=credits,recommendations,similar,external_ids");
            if (raw != null && raw.trim().startsWith("{")) { isSeries = true; kind = "tv"; }
        }
        if (raw == null || !raw.trim().startsWith("{")) return null;

        try {
            JSONObject d = new JSONObject(raw);
            Details out = new Details();
            out.tmdbId = id;
            out.isSeries = isSeries;
            out.title = d.optString(isSeries ? "name" : "title", d.optString("title", d.optString("name", name))).trim();
            out.overview = d.optString("overview", "").trim();
            out.tagline = d.optString("tagline", "").trim();
            String rel = d.optString(isSeries ? "first_air_date" : "release_date", "").trim();
            if (rel.length() >= 4) out.year = rel.substring(0, 4);
            out.status = d.optString("status", "").trim();

            double va = d.optDouble("vote_average", 0);
            int vc = d.optInt("vote_count", 0);
            if (va > 0) {
                out.rating = String.format(Locale.US, "%.1f", va);
                out.voteText = out.rating + " / 10" + (vc > 0 ? " (" + vc + " votes)" : "");
            }

            if (!isSeries) {
                int rt = d.optInt("runtime", 0);
                if (rt > 0) out.runtime = rt >= 60 ? (rt / 60) + "h " + (rt % 60) + "m" : rt + "m";
            } else {
                int seasons = d.optInt("number_of_seasons", 1);
                int eps = d.optInt("number_of_episodes", 0);
                out.totalSeasons = Math.max(1, seasons);
                out.runtime = (seasons == 1 ? "1 Season" : seasons + " Seasons") + (eps > 0 ? " \u00B7 " + eps + " Episodes" : "");
            }

            JSONObject ext = d.optJSONObject("external_ids");
            String extImdb = ext != null ? ext.optString("imdb_id", "").trim() : d.optString("imdb_id", "").trim();
            out.imdbId = extImdb.startsWith("tt") ? extImdb : (imdbId != null ? imdbId : "");
            if (out.imdbId.startsWith("tt")) imdbCache.put(kind + ":" + id, out.imdbId);

            String bp = d.optString("backdrop_path", "").trim();
            if (!bp.isEmpty() && !bp.equals("null")) out.backdrop = IMG + "w780" + bp;
            String pp = d.optString("poster_path", "").trim();
            if (!pp.isEmpty() && !pp.equals("null")) out.poster = IMG + "w500" + pp;

            JSONArray gArr = d.optJSONArray("genres");
            List<String> gNames = new ArrayList<>(), gIds = new ArrayList<>();
            for (int i = 0; gArr != null && i < gArr.length(); i++) {
                JSONObject g = gArr.optJSONObject(i);
                if (g == null) continue;
                String gn = g.optString("name", "").trim();
                int gid = g.optInt("id", 0);
                if (!gn.isEmpty()) gNames.add(gn);
                if (gid > 0 && gIds.size() < 2) gIds.add(String.valueOf(gid));
            }
            out.genresText = TextUtils.join(", ", gNames);
            out.genreIds = TextUtils.join(",", gIds);

            JSONArray lArr = d.optJSONArray("spoken_languages");
            List<String> lNames = new ArrayList<>();
            for (int i = 0; lArr != null && i < lArr.length(); i++) {
                JSONObject l = lArr.optJSONObject(i);
                if (l == null) continue;
                String ln = l.optString("english_name", l.optString("name", "")).trim();
                if (!ln.isEmpty() && !lNames.contains(ln)) lNames.add(ln);
            }
            out.languages = TextUtils.join(", ", lNames);

            // Cast (with circular profile photos)
            JSONObject credits = d.optJSONObject("credits");
            JSONArray castArr = credits != null ? credits.optJSONArray("cast") : null;
            for (int i = 0; castArr != null && i < castArr.length() && out.cast.size() < 25; i++) {
                JSONObject c = castArr.optJSONObject(i);
                if (c == null) continue;
                CastMember cm = new CastMember();
                cm.id = c.optInt("id", 0);
                cm.name = c.optString("name", "").trim();
                cm.character = c.optString("character", "").trim();
                String prof = c.optString("profile_path", "").trim();
                if (!prof.isEmpty() && !prof.equals("null")) cm.photo = IMG + "w185" + prof;
                if (cm.id > 0 && !cm.name.isEmpty()) out.cast.add(cm);
            }

            // Related movies/series: Recommendations first, then Similar (deduplicated)
            Map<Integer, TitleCard> relMap = new LinkedHashMap<>();
            addCards(d.optJSONObject("recommendations"), kind, id, relMap);
            addCards(d.optJSONObject("similar"), kind, id, relMap);
            // If TMDB had fewer than 8 related, top up with same-genre Discover!
            if (relMap.size() < 8 && !out.genreIds.isEmpty()) {
                String discRaw = apiGet("/discover/" + kind + "?language=en-US&sort_by=popularity.desc&with_genres=" + out.genreIds + "&page=1");
                if (discRaw != null && discRaw.trim().startsWith("{")) {
                    addCards(new JSONObject(discRaw), kind, id, relMap);
                }
            }
            out.related.addAll(relMap.values());

            detailsCache.put(key, out);
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    private static void addCards(JSONObject wrapper, String fallbackKind, int excludeId, Map<Integer, TitleCard> out) {
        if (wrapper == null) return;
        JSONArray arr = wrapper.optJSONArray("results");
        if (arr == null) return;
        for (int i = 0; i < arr.length() && out.size() < 24; i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m == null) continue;
            int id = m.optInt("id", 0);
            if (id <= 0 || id == excludeId || out.containsKey(id)) continue;
            String pp = m.optString("poster_path", "").trim();
            if (pp.isEmpty() || pp.equals("null")) continue;
            TitleCard c = new TitleCard();
            c.tmdbId = id;
            String mt = m.optString("media_type", fallbackKind);
            c.mediaType = "tv".equals(mt) ? "tv" : "movie";
            c.title = m.optString("title", m.optString("name", "")).trim();
            String dt = m.optString("release_date", m.optString("first_air_date", "")).trim();
            if (dt.length() >= 4) c.year = dt.substring(0, 4);
            double va = m.optDouble("vote_average", 0);
            if (va > 0) c.rating = String.format(Locale.US, "%.1f", va);
            c.poster = IMG + "w342" + pp;
            c.overview = m.optString("overview", "").trim();
            if (!c.title.isEmpty()) out.put(id, c);
        }
    }

    static List<EpItem> fetchSeasonEpisodes(int tmdbId, int seasonNum) {
        if (tmdbId <= 0 || seasonNum <= 0) return Collections.emptyList();
        String key = tmdbId + ":s" + seasonNum;
        List<EpItem> hit = seasonCache.get(key);
        if (hit != null) return hit;

        List<EpItem> out = new ArrayList<>();
        String raw = apiGet("/tv/" + tmdbId + "/season/" + seasonNum + "?language=en-US");
        if (raw != null && raw.trim().startsWith("{")) {
            try {
                JSONArray eps = new JSONObject(raw).optJSONArray("episodes");
                for (int i = 0; eps != null && i < eps.length(); i++) {
                    JSONObject e = eps.optJSONObject(i);
                    if (e == null) continue;
                    EpItem it = new EpItem();
                    it.season = seasonNum;
                    it.number = e.optInt("episode_number", i + 1);
                    it.name = e.optString("name", "Episode " + it.number).trim();
                    it.overview = e.optString("overview", "").trim();
                    String st = e.optString("still_path", "").trim();
                    if (!st.isEmpty() && !st.equals("null")) it.still = IMG + "w300" + st;
                    out.add(it);
                }
            } catch (Throwable ignored) { }
        }
        if (!out.isEmpty()) seasonCache.put(key, out);
        return out;
    }

    static String fetchImdbId(int tmdbId, boolean isSeries) {
        if (tmdbId <= 0) return "";
        String kind = isSeries ? "tv" : "movie";
        String key = kind + ":" + tmdbId;
        String hit = imdbCache.get(key);
        if (hit != null) return hit;
        String raw = apiGet("/" + kind + "/" + tmdbId + "/external_ids");
        if (raw != null && raw.trim().startsWith("{")) {
            try {
                String id = new JSONObject(raw).optString("imdb_id", "").trim();
                if (id.startsWith("tt")) {
                    imdbCache.put(key, id);
                    return id;
                }
            } catch (Throwable ignored) { }
        }
        return "";
    }

    /** Opens any TMDB TitleCard in TitleActivity (auto-resolving its IMDb ID so all 30 servers & episodes work!). */
    static void openCard(Activity a, TitleCard card, boolean finishCurrent) {
        if (a == null || a.isFinishing() || card == null) return;
        if (card.imdbId != null && card.imdbId.startsWith("tt")) {
            launchTitle(a, card.imdbId, card, finishCurrent);
            return;
        }
        Toast.makeText(a, "Opening " + card.title + "...", Toast.LENGTH_SHORT).show();
        App.io.execute(() -> {
            String imdb = fetchImdbId(card.tmdbId, card.isSeries());
            if (imdb.isEmpty()) imdb = Subs.imdbFor(card.title, card.isSeries());
            final String resolved = imdb == null ? "" : imdb;
            App.main.post(() -> {
                if (a.isFinishing()) return;
                launchTitle(a, resolved, card, finishCurrent);
            });
        });
    }

    private static void launchTitle(Activity a, String imdbId, TitleCard c, boolean finishCurrent) {
        Intent in = new Intent(a, TitleActivity.class)
            .putExtra("id", imdbId.isEmpty() ? ("tmdb:" + c.tmdbId) : imdbId)
            .putExtra("tmdb", String.valueOf(c.tmdbId))
            .putExtra("type", c.isSeries() ? "series" : "movie")
            .putExtra("name", c.title)
            .putExtra("year", c.year)
            .putExtra("poster", c.poster);
        a.startActivity(in);
        if (finishCurrent) a.finish();
    }

    // ==================== CIRCULAR CAST CAROUSEL (SHARED BY PLAYER & TITLE SHEET) ====================

    static View buildCastStrip(Activity a, List<CastMember> cast, boolean finishOnOpen) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (cast == null || cast.isEmpty()) {
            wrap.setVisibility(View.GONE);
            return wrap;
        }

        TextView head = new TextView(a);
        head.setText("Cast");
        head.setTextColor(Color.WHITE);
        head.setTextSize(17);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(0, Home.dp(a, 6), 0, Home.dp(a, 10));
        wrap.addView(head);

        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(0, 0, 0, Home.dp(a, 12));

        int avatarPx = Home.dp(a, 68);
        int cardW = Home.dp(a, 84);
        for (CastMember cm : cast) {
            LinearLayout item = new LinearLayout(a);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(Home.dp(a, 3), Home.dp(a, 4), Home.dp(a, 3), Home.dp(a, 4));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(cardW, -2);
            ilp.rightMargin = Home.dp(a, 6);

            FrameLayout circle = new FrameLayout(a);
            GradientDrawable cbg = new GradientDrawable();
            cbg.setShape(GradientDrawable.OVAL);
            cbg.setColor(0xFF262230);
            circle.setBackground(cbg);
            circle.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            circle.setClipToOutline(true);

            TextView initials = new TextView(a);
            initials.setText(cm.name.isEmpty() ? "?" : cm.name.substring(0, 1).toUpperCase(Locale.ROOT));
            initials.setTextColor(0x88FFFFFF);
            initials.setTextSize(22);
            initials.setTypeface(Typeface.DEFAULT_BOLD);
            initials.setGravity(Gravity.CENTER);
            circle.addView(initials, new FrameLayout.LayoutParams(-1, -1));

            ImageView img = new ImageView(a);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            circle.addView(img, new FrameLayout.LayoutParams(-1, -1));
            if (!cm.photo.isEmpty()) loadInto(img, initials, cm.photo, avatarPx);

            item.addView(circle, new LinearLayout.LayoutParams(avatarPx, avatarPx));

            TextView nm = new TextView(a);
            nm.setText(cm.name);
            nm.setTextColor(Color.WHITE);
            nm.setTextSize(11);
            nm.setTypeface(Typeface.DEFAULT_BOLD);
            nm.setGravity(Gravity.CENTER);
            nm.setMaxLines(2);
            nm.setEllipsize(TextUtils.TruncateAt.END);
            nm.setPadding(0, Home.dp(a, 6), 0, 0);
            item.addView(nm, new LinearLayout.LayoutParams(-1, -2));

            if (!cm.character.isEmpty()) {
                TextView ch = new TextView(a);
                ch.setText(cm.character);
                ch.setTextColor(Home.MUTED);
                ch.setTextSize(10);
                ch.setGravity(Gravity.CENTER);
                ch.setSingleLine();
                ch.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(ch, new LinearLayout.LayoutParams(-1, -2));
            }

            item.setClickable(true);
            item.setFocusable(true);
            item.setOnClickListener(v -> showActorSheet(a, cm.id, cm.name, finishOnOpen));
            row.addView(item, ilp);
        }
        hs.addView(row);
        wrap.addView(hs);
        return wrap;
    }

    // ==================== ACTOR PROFILE & FULL FILMOGRAPHY BOTTOM SHEET ====================

    static void showActorSheet(Activity a, int personId, String fallbackName, boolean finishParentOnOpen) {
        if (a == null || a.isFinishing() || personId <= 0) return;

        Dialog dlg = new Dialog(a);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(a);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF121018);
        float r = Home.dp(a, 20);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);

        // Drag handle + close header
        LinearLayout topHandle = new LinearLayout(a);
        topHandle.setOrientation(LinearLayout.VERTICAL);
        topHandle.setGravity(Gravity.CENTER_HORIZONTAL);
        topHandle.setPadding(Home.dp(a, 16), Home.dp(a, 10), Home.dp(a, 16), Home.dp(a, 6));
        View bar = new View(a);
        bar.setBackground(Home.rounded(0x33FFFFFF, Home.dp(a, 2)));
        topHandle.addView(bar, new LinearLayout.LayoutParams(Home.dp(a, 44), Home.dp(a, 4)));
        sheet.addView(topHandle);

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Home.dp(a, 16), Home.dp(a, 6), Home.dp(a, 16), Home.dp(a, 24));
        scroll.addView(body);

        // Initial loading state
        LinearLayout spinWrap = new LinearLayout(a);
        spinWrap.setOrientation(LinearLayout.VERTICAL);
        spinWrap.setGravity(Gravity.CENTER);
        spinWrap.setPadding(0, Home.dp(a, 60), 0, Home.dp(a, 60));
        spinWrap.addView(new Home.Spinner(a), new LinearLayout.LayoutParams(Home.dp(a, 40), Home.dp(a, 40)));
        TextView lt = new TextView(a);
        lt.setText("Loading " + fallbackName + "...");
        lt.setTextColor(Home.MUTED);
        lt.setTextSize(13);
        lt.setPadding(0, Home.dp(a, 12), 0, 0);
        spinWrap.addView(lt);
        body.addView(spinWrap);

        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, (int) (a.getResources().getDisplayMetrics().heightPixels * 0.84f)));

        dlg.setContentView(sheet);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(-1, -2);
            w.setDimAmount(0.65f);
        }
        dlg.show();

        // Slide-up entrance animation
        sheet.setTranslationY(Home.dp(a, 220));
        sheet.animate().translationY(0).setDuration(260).start();

        App.io.execute(() -> {
            String raw = apiGet("/person/" + personId + "?language=en-US&append_to_response=combined_credits,external_ids");
            App.main.post(() -> {
                if (a.isFinishing() || !dlg.isShowing()) return;
                body.removeAllViews();
                if (raw == null || !raw.trim().startsWith("{")) {
                    TextView err = new TextView(a);
                    err.setText("Could not load actor details right now.");
                    err.setTextColor(Home.MUTED);
                    err.setGravity(Gravity.CENTER);
                    err.setPadding(0, Home.dp(a, 40), 0, Home.dp(a, 40));
                    body.addView(err);
                    return;
                }
                renderActorContent(a, dlg, body, raw, fallbackName, finishParentOnOpen);
            });
        });
    }

    private static void renderActorContent(Activity a, Dialog dlg, LinearLayout body, String raw, String fallbackName, boolean finishParentOnOpen) {
        try {
            JSONObject p = new JSONObject(raw);
            String name = p.optString("name", fallbackName).trim();
            String prof = p.optString("profile_path", "").trim();
            String dept = p.optString("known_for_department", "").trim();
            String bday = p.optString("birthday", "").trim();
            String dday = p.optString("deathday", "").trim();
            String place = p.optString("place_of_birth", "").trim();
            String bio = p.optString("biography", "").trim();

            // Header row: Actor photo + info
            LinearLayout hdr = new LinearLayout(a);
            hdr.setGravity(Gravity.TOP);

            FrameLayout photoBox = new FrameLayout(a);
            photoBox.setBackground(Home.rounded(0xFF262230, Home.dp(a, 12)));
            photoBox.setClipToOutline(true);
            ImageView photo = new ImageView(a);
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            photoBox.addView(photo, new FrameLayout.LayoutParams(-1, -1));
            if (!prof.isEmpty() && !prof.equals("null")) loadInto(photo, null, IMG + "w342" + prof, Home.dp(a, 92));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Home.dp(a, 92), Home.dp(a, 132));
            plp.rightMargin = Home.dp(a, 14);
            hdr.addView(photoBox, plp);

            LinearLayout meta = new LinearLayout(a);
            meta.setOrientation(LinearLayout.VERTICAL);
            TextView nt = new TextView(a);
            nt.setText(name);
            nt.setTextColor(Color.WHITE);
            nt.setTextSize(21);
            nt.setTypeface(Typeface.DEFAULT_BOLD);
            meta.addView(nt);

            if (!dept.isEmpty()) {
                TextView dt = new TextView(a);
                dt.setText(dept);
                dt.setTextColor(Home.ACCENT);
                dt.setTextSize(12);
                dt.setTypeface(Typeface.DEFAULT_BOLD);
                dt.setPadding(0, Home.dp(a, 3), 0, 0);
                meta.addView(dt);
            }
            if (!bday.isEmpty() && !bday.equals("null")) {
                TextView bt = new TextView(a);
                bt.setText((!dday.isEmpty() && !dday.equals("null")) ? ("Born: " + bday + " \u00B7 Died: " + dday) : ("Born: " + bday));
                bt.setTextColor(Home.MUTED);
                bt.setTextSize(12);
                bt.setPadding(0, Home.dp(a, 6), 0, 0);
                meta.addView(bt);
            }
            if (!place.isEmpty() && !place.equals("null")) {
                TextView pt = new TextView(a);
                pt.setText(place);
                pt.setTextColor(Home.MUTED);
                pt.setTextSize(12);
                pt.setMaxLines(2);
                pt.setEllipsize(TextUtils.TruncateAt.END);
                pt.setPadding(0, Home.dp(a, 2), 0, 0);
                meta.addView(pt);
            }
            hdr.addView(meta, new LinearLayout.LayoutParams(0, -2, 1));
            body.addView(hdr);

            // Expandable bio
            if (!bio.isEmpty()) {
                final boolean[] exp = {false};
                TextView bioTv = new TextView(a);
                bioTv.setText(bio);
                bioTv.setTextColor(0xBBFFFFFF);
                bioTv.setTextSize(12.5f);
                bioTv.setLineSpacing(Home.dp(a, 2), 1.1f);
                bioTv.setMaxLines(4);
                bioTv.setEllipsize(TextUtils.TruncateAt.END);
                bioTv.setPadding(0, Home.dp(a, 12), 0, 0);
                body.addView(bioTv);

                TextView more = new TextView(a);
                more.setText("...more");
                more.setTextColor(Color.WHITE);
                more.setTextSize(12);
                more.setTypeface(Typeface.DEFAULT_BOLD);
                more.setPadding(0, Home.dp(a, 4), 0, 0);
                View.OnClickListener toggleBio = v -> {
                    exp[0] = !exp[0];
                    bioTv.setMaxLines(exp[0] ? Integer.MAX_VALUE : 4);
                    bioTv.setEllipsize(exp[0] ? null : TextUtils.TruncateAt.END);
                    more.setText(exp[0] ? "Show less" : "...more");
                };
                bioTv.setOnClickListener(toggleBio);
                more.setOnClickListener(toggleBio);
                body.addView(more);
            }

            // Parse combined_credits -> unique sorted list of ALL movies & TV shows
            List<TitleCard> allCredits = new ArrayList<>();
            Map<String, TitleCard> uniq = new LinkedHashMap<>();
            JSONObject cc = p.optJSONObject("combined_credits");
            JSONArray arr = cc != null ? cc.optJSONArray("cast") : null;
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject c = arr.optJSONObject(i);
                if (c == null) continue;
                String mt = c.optString("media_type", "");
                if (!"movie".equals(mt) && !"tv".equals(mt)) continue;
                int id = c.optInt("id", 0);
                if (id <= 0) continue;
                String k = mt + "-" + id;
                if (uniq.containsKey(k)) continue;
                TitleCard tc = new TitleCard();
                tc.tmdbId = id;
                tc.mediaType = mt;
                tc.title = c.optString("title", c.optString("name", "Unknown")).trim();
                String dt = c.optString("release_date", c.optString("first_air_date", "")).trim();
                if (dt.length() >= 4) tc.year = dt.substring(0, 4);
                double va = c.optDouble("vote_average", 0);
                if (va > 0) tc.rating = String.format(Locale.US, "%.1f", va);
                String pp = c.optString("poster_path", "").trim();
                if (!pp.isEmpty() && !pp.equals("null")) tc.poster = IMG + "w342" + pp;
                tc.popularity = c.optDouble("popularity", 0);
                uniq.put(k, tc);
            }
            allCredits.addAll(uniq.values());
            allCredits.sort((x, y) -> {
                int xp = x.poster.isEmpty() ? 0 : 1, yp = y.poster.isEmpty() ? 0 : 1;
                if (xp != yp) return Integer.compare(yp, xp);
                return Double.compare(y.popularity, x.popularity);
            });

            // Filmography Heading + Filter Chips (All | Movies | TV Shows)
            TextView fHead = new TextView(a);
            fHead.setText("Filmography (" + allCredits.size() + ")");
            fHead.setTextColor(Color.WHITE);
            fHead.setTextSize(16);
            fHead.setTypeface(Typeface.DEFAULT_BOLD);
            fHead.setPadding(0, Home.dp(a, 18), 0, Home.dp(a, 10));
            body.addView(fHead);

            LinearLayout chips = new LinearLayout(a);
            LinearLayout gridHolder = new LinearLayout(a);
            gridHolder.setOrientation(LinearLayout.VERTICAL);

            final String[] filter = {"all"};
            TextView cAll = filterChip(a, "All"), cMov = filterChip(a, "Movies"), cTv = filterChip(a, "TV Shows");
            chips.addView(cAll);
            chips.addView(cMov);
            chips.addView(cTv);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.bottomMargin = Home.dp(a, 12);
            body.addView(chips, clp);
            body.addView(gridHolder);

            Runnable renderGrid = () -> {
                styleFilter(cAll, "all".equals(filter[0]), a);
                styleFilter(cMov, "movie".equals(filter[0]), a);
                styleFilter(cTv, "tv".equals(filter[0]), a);

                List<TitleCard> list = new ArrayList<>();
                for (TitleCard tc : allCredits) {
                    if ("all".equals(filter[0]) || filter[0].equals(tc.mediaType)) list.add(tc);
                }
                fHead.setText("Filmography (" + list.size() + ")");
                gridHolder.removeAllViews();

                if (list.isEmpty()) {
                    TextView em = new TextView(a);
                    em.setText("No titles found.");
                    em.setTextColor(Home.MUTED);
                    em.setGravity(Gravity.CENTER);
                    em.setPadding(0, Home.dp(a, 24), 0, Home.dp(a, 24));
                    gridHolder.addView(em);
                    return;
                }

                int cols = App.tv ? 5 : 3;
                int gap = Home.dp(a, 8);
                int avail = a.getResources().getDisplayMetrics().widthPixels - Home.dp(a, 32) - gap * (cols - 1);
                int cellW = Math.max(Home.dp(a, 90), avail / cols);
                int cellH = cellW * 3 / 2;

                int maxShow = Math.min(list.size(), 90);
                LinearLayout row = null;
                for (int i = 0; i < maxShow; i++) {
                    if (i % cols == 0) {
                        row = new LinearLayout(a);
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                        rlp.bottomMargin = Home.dp(a, 12);
                        gridHolder.addView(row, rlp);
                    }
                    TitleCard tc = list.get(i);
                    LinearLayout tile = new LinearLayout(a);
                    tile.setOrientation(LinearLayout.VERTICAL);
                    FrameLayout art = new FrameLayout(a);
                    art.setBackground(Home.rounded(Home.colorFor(tc.title), Home.dp(a, 9)));
                    art.setClipToOutline(true);

                    TextView let = new TextView(a);
                    let.setText(tc.title.isEmpty() ? "?" : tc.title.substring(0, 1).toUpperCase(Locale.ROOT));
                    let.setTextColor(0x55FFFFFF);
                    let.setTextSize(26);
                    let.setTypeface(Typeface.DEFAULT_BOLD);
                    let.setGravity(Gravity.CENTER);
                    art.addView(let, new FrameLayout.LayoutParams(-1, -1));

                    ImageView iv = new ImageView(a);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    art.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                    if (!tc.poster.isEmpty()) loadInto(iv, let, tc.poster, cellW);

                    TextView badge = new TextView(a);
                    badge.setText(tc.isSeries() ? "TV" : "MOVIE");
                    badge.setTextColor(Color.WHITE);
                    badge.setTextSize(8.5f);
                    badge.setTypeface(Typeface.DEFAULT_BOLD);
                    badge.setPadding(Home.dp(a, 5), Home.dp(a, 2), Home.dp(a, 5), Home.dp(a, 2));
                    badge.setBackground(Home.rounded(0xCC0E0C13, Home.dp(a, 5)));
                    FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
                    bp.setMargins(Home.dp(a, 5), Home.dp(a, 5), 0, 0);
                    art.addView(badge, bp);

                    if (!tc.rating.isEmpty()) {
                        TextView rt = new TextView(a);
                        rt.setText("\u2605 " + tc.rating);
                        rt.setTextColor(Home.AMBER);
                        rt.setTextSize(9);
                        rt.setTypeface(Typeface.DEFAULT_BOLD);
                        rt.setPadding(Home.dp(a, 5), Home.dp(a, 2), Home.dp(a, 5), Home.dp(a, 2));
                        rt.setBackground(Home.rounded(0xCC0E0C13, Home.dp(a, 5)));
                        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
                        rp.setMargins(0, 0, Home.dp(a, 5), Home.dp(a, 5));
                        art.addView(rt, rp);
                    }

                    tile.addView(art, new LinearLayout.LayoutParams(cellW, cellH));

                    TextView nm = new TextView(a);
                    nm.setText(tc.title);
                    nm.setTextColor(Color.WHITE);
                    nm.setTextSize(11);
                    nm.setTypeface(Typeface.DEFAULT_BOLD);
                    nm.setSingleLine();
                    nm.setEllipsize(TextUtils.TruncateAt.END);
                    nm.setPadding(Home.dp(a, 2), Home.dp(a, 4), Home.dp(a, 2), 0);
                    tile.addView(nm, new LinearLayout.LayoutParams(cellW, -2));

                    TextView yr = new TextView(a);
                    yr.setText(tc.year);
                    yr.setTextColor(Home.MUTED);
                    yr.setTextSize(10);
                    yr.setPadding(Home.dp(a, 2), 0, Home.dp(a, 2), 0);
                    tile.addView(yr, new LinearLayout.LayoutParams(cellW, -2));

                    tile.setOnClickListener(v -> {
                        dlg.dismiss();
                        openCard(a, tc, finishParentOnOpen);
                    });

                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(cellW, -2);
                    if ((i % cols) != cols - 1) tlp.rightMargin = gap;
                    row.addView(tile, tlp);
                }
            };

            cAll.setOnClickListener(v -> { filter[0] = "all"; renderGrid.run(); });
            cMov.setOnClickListener(v -> { filter[0] = "movie"; renderGrid.run(); });
            cTv.setOnClickListener(v -> { filter[0] = "tv"; renderGrid.run(); });
            renderGrid.run();
        } catch (Throwable ignored) { }
    }

    private static TextView filterChip(Activity a, String label) {
        TextView t = new TextView(a);
        t.setText(label);
        t.setTextSize(12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(Home.dp(a, 14), Home.dp(a, 7), Home.dp(a, 14), Home.dp(a, 7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = Home.dp(a, 8);
        t.setLayoutParams(lp);
        return t;
    }

    private static void styleFilter(TextView t, boolean active, Activity a) {
        t.setTextColor(active ? Color.BLACK : Color.WHITE);
        t.setBackground(Home.rounded(active ? Color.WHITE : 0xFF262230, Home.dp(a, 18)));
    }

    // ==================== VIBRANT SCENE COLOR EXTRACTOR (LIVE AMBIENT BACKGROUND) ====================

    /** Extracts the most vibrant dominant color from a live video frame (skips black letterbox bars & greys). */
    static int extractVibrantColor(Bitmap bmp, int fallback) {
        if (bmp == null || bmp.isRecycled()) return fallback;
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w < 4 || h < 4) return fallback;
        int[] px = new int[w * h];
        try { bmp.getPixels(px, 0, w, 0, 0, w, h); } catch (Throwable e) { return fallback; }

        double[] wSum = new double[24], rSum = new double[24], gSum = new double[24], bSum = new double[24];
        float[] hsv = new float[3];
        // Sample inner 80% to ignore letterbox bars
        int y0 = h / 8, y1 = h - h / 8;
        int x0 = w / 10, x1 = w - w / 10;
        for (int y = y0; y < y1; y += 2) {
            int row = y * w;
            for (int x = x0; x < x1; x += 2) {
                int c = px[row + x];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                if (r + g + b < 45) continue;
                Color.RGBToHSV(r, g, b, hsv);
                double wgt = hsv[1] * hsv[2];
                if (wgt < 0.06) continue;
                int bin = Math.min(23, Math.max(0, (int) (hsv[0] / 15f)));
                wSum[bin] += wgt;
                rSum[bin] += r * wgt;
                gSum[bin] += g * wgt;
                bSum[bin] += b * wgt;
            }
        }
        int best = -1;
        double bestW = 0;
        for (int i = 0; i < 24; i++) {
            if (wSum[i] > bestW) { bestW = wSum[i]; best = i; }
        }
        if (best < 0 || bestW < 0.3) return fallback;

        int avg = Color.rgb(
            Math.min(255, Math.max(0, (int) Math.round(rSum[best] / bestW))),
            Math.min(255, Math.max(0, (int) Math.round(gSum[best] / bestW))),
            Math.min(255, Math.max(0, (int) Math.round(bSum[best] / bestW)))
        );
        Color.colorToHSV(avg, hsv);
        hsv[1] = Math.min(0.95f, Math.max(0.48f, hsv[1]));
        hsv[2] = Math.min(0.88f, Math.max(0.45f, hsv[2]));
        return Color.HSVToColor(hsv);
    }

    // ==================== SMART HANNUTV SHARE LINK ====================

    static String buildShareUrl(String title, String imdbId, String tmdbId, boolean isSeries, int season, int episode) {
        String base = HannuConfig.websiteUrl();
        if (!base.endsWith("/")) base += "/";
        try {
            StringBuilder sb = new StringBuilder(base).append("?hannu_play=1");
            if (imdbId != null && imdbId.startsWith("tt")) sb.append("&id=").append(URLEncoder.encode(imdbId, "UTF-8"));
            if (tmdbId != null && !tmdbId.isEmpty()) sb.append("&tmdb=").append(URLEncoder.encode(tmdbId, "UTF-8"));
            sb.append("&type=").append(isSeries ? "series" : "movie");
            if (title != null && !title.isEmpty()) sb.append("&name=").append(URLEncoder.encode(title, "UTF-8"));
            if (isSeries && season > 0) sb.append("&s=").append(season);
            if (isSeries && episode > 0) sb.append("&e=").append(episode);
            return sb.toString();
        } catch (Throwable e) {
            return base;
        }
    }

    static void shareTitle(Activity a, String title, String imdbId, String tmdbId, boolean isSeries, int season, int episode) {
        if (a == null || a.isFinishing()) return;
        String clean = Home.cleanDisplayTitle(title);
        if (clean.isEmpty()) clean = "HANNUTV";
        String link = buildShareUrl(clean, imdbId, tmdbId, isSeries, season, episode);
        String msg = "Watch \"" + clean + "\" FREE in HD on HANNUTV!\n\nTap to play directly in HANNUTV (or download the app):\n" + link;
        try {
            Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, clean + " - HANNUTV")
                .putExtra(Intent.EXTRA_TEXT, msg);
            a.startActivity(Intent.createChooser(send, "Share " + clean));
        } catch (Throwable t) {
            Toast.makeText(a, "Could not open Share menu", Toast.LENGTH_SHORT).show();
        }
    }

    // ==================== IMAGE HELPER (USES HOME CACHE + WARP) ====================

    static void loadInto(ImageView iv, View placeholder, String url, int minPx) {
        if (iv == null || url == null || !url.startsWith("http")) return;
        String key = url + "@" + minPx;
        iv.setTag(key);
        Bitmap hit = Home.images.get(key);
        if (hit != null) {
            iv.setImageBitmap(hit);
            if (placeholder != null) placeholder.setVisibility(View.GONE);
            return;
        }
        Home.imagePool.execute(() -> {
            Bitmap b = Home.fetch(url, minPx);
            if (b == null) return;
            Home.images.put(key, b);
            App.main.post(() -> {
                if (key.equals(iv.getTag())) {
                    iv.setImageBitmap(b);
                    if (placeholder != null) placeholder.setVisibility(View.GONE);
                }
            });
        });
    }

    /** Crisp native vector Share icon (3 connected nodes — replaces ic_p_forward "+10" icon on Share buttons!). */
    static android.graphics.drawable.Drawable shareIcon(android.content.Context c, int color) {
        int px = Home.dp(c, 18);
        android.graphics.drawable.Drawable d = new android.graphics.drawable.Drawable() {
            final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(android.graphics.Canvas cv) {
                android.graphics.Rect b = getBounds();
                float w = b.width(), h = b.height();
                if (w <= 0 || h <= 0) return;
                p.setColor(color);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, w * 0.11f));
                p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                float x1 = b.left + w * 0.22f, y1 = b.top + h * 0.50f;
                float x2 = b.left + w * 0.76f, y2 = b.top + h * 0.22f;
                float x3 = b.left + w * 0.76f, y3 = b.top + h * 0.78f;
                cv.drawLine(x1, y1, x2, y2, p);
                cv.drawLine(x1, y1, x3, y3, p);
                p.setStyle(android.graphics.Paint.Style.FILL);
                float r = w * 0.16f;
                cv.drawCircle(x1, y1, r, p);
                cv.drawCircle(x2, y2, r, p);
                cv.drawCircle(x3, y3, r, p);
            }
            @Override public void setAlpha(int a) { p.setAlpha(a); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
        d.setBounds(0, 0, px, px);
        return d;
    }

    /**
     * Ultra-fast zero-allocation 8-Zone RGB Extractor for 0.1s (100ms) real-time Ambilight!
     * Extracts independent vibrant colors from 8 perimeter cells of the live movie frame:
     *   0: Top-Left, 1: Top-Center, 2: Top-Right, 3: Mid-Right,
     *   4: Bottom-Right, 5: Bottom-Center, 6: Bottom-Left, 7: Mid-Left
     */
    static void extract8ZoneRgb(Bitmap bmp, int[] pxBuf, int[] outZones, float[] hsvTmp) {
        if (bmp == null || bmp.isRecycled() || outZones == null || outZones.length < 8) return;
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w < 6 || h < 6 || pxBuf.length < w * h) return;
        try { bmp.getPixels(pxBuf, 0, w, 0, 0, w, h); } catch (Throwable e) { return; }

        // Trim outer 8% to skip baked-in letterbox black bars
        int padX = Math.max(1, w / 12), padY = Math.max(1, h / 10);
        int iw = Math.max(3, w - padX * 2), ih = Math.max(3, h - padY * 2);

        // 8 perimeter cells in a 3x3 grid
        int[][] cells = {
            {0, 0}, {1, 0}, {2, 0}, {2, 1},
            {2, 2}, {1, 2}, {0, 2}, {0, 1}
        };

        int fallback = 0;
        boolean[] valid = new boolean[8];

        for (int z = 0; z < 8; z++) {
            int cx = cells[z][0], cy = cells[z][1];
            int x0 = padX + (iw * cx) / 3, x1 = padX + (iw * (cx + 1)) / 3;
            int y0 = padY + (ih * cy) / 3, y1 = padY + (ih * (cy + 1)) / 3;

            double rSum = 0, gSum = 0, bSum = 0, wSum = 0;
            double rAll = 0, gAll = 0, bAll = 0;
            int cntAll = 0;

            for (int y = y0; y < y1; y++) {
                int row = y * w;
                for (int x = x0; x < x1; x++) {
                    int c = pxBuf[row + x];
                    int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                    int sum = r + g + b;
                    if (sum < 24) continue;
                    rAll += r; gAll += g; bAll += b; cntAll++;
                    Color.RGBToHSV(r, g, b, hsvTmp);
                    // Heavily favor colorful/saturated pixels so RGB zones stay vibrant & distinct!
                    double wgt = 0.08 + (hsvTmp[1] * hsvTmp[1]) * hsvTmp[2] * 4.0;
                    rSum += r * wgt;
                    gSum += g * wgt;
                    bSum += b * wgt;
                    wSum += wgt;
                }
            }

            if (wSum > 0.25 && cntAll > 0) {
                int rr = Math.min(255, Math.max(0, (int) Math.round(rSum / wSum)));
                int gg = Math.min(255, Math.max(0, (int) Math.round(gSum / wSum)));
                int bb = Math.min(255, Math.max(0, (int) Math.round(bSum / wSum)));
                Color.RGBToHSV(rr, gg, bb, hsvTmp);
                // Boost vividness so left/right RGB colors pop cleanly against dark UI
                if (hsvTmp[1] > 0.08f) {
                    hsvTmp[1] = Math.min(1.0f, Math.max(0.55f, hsvTmp[1] * 1.45f));
                } else {
                    // Subtle cool-warm tint for near-monochrome scenes based on average luma
                    hsvTmp[1] = 0.35f;
                }
                hsvTmp[2] = Math.min(0.95f, Math.max(0.42f, hsvTmp[2] * 1.25f));
                int col = Color.HSVToColor(hsvTmp);
                outZones[z] = col;
                valid[z] = true;
                if (fallback == 0) fallback = col;
            }
        }

        if (fallback != 0) {
            for (int z = 0; z < 8; z++) {
                if (!valid[z]) outZones[z] = fallback;
            }
        }
    }
}
