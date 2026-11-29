package me.champdev.weblock;

import android.graphics.Bitmap;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** One movie or series: poster, details, episodes by season, and Watch on the site you picked (its search box is filled in for you). */
public class TitleActivity extends Home {
    final Catalog.Title t = new Catalog.Title();
    static final int PAGE = 100;   // episode rows added at a time as the page is scrolled
    int season = 1, shownEps = PAGE;
    boolean refocus = true, adShownThisTitle = false, slidIn = false, autoPlayDone = false;
    View bannerView;   // TV: land on Watch when the screen first appears, not after every season click
    HannuTmdb.Details tmdbDetails;
    android.animation.ObjectAnimator watchPulseX, watchPulseY;

    @Override boolean tabs() { return false; }

    @Override protected void onCreate(Bundle state) {
        t.id = getIntent().getStringExtra("id");
        t.type = getIntent().getStringExtra("type");
        t.name = getIntent().getStringExtra("name");
        t.year = String.valueOf(getIntent().getStringExtra("year"));
        t.poster = String.valueOf(getIntent().getStringExtra("poster"));
        t.anime = getIntent().getBooleanExtra("anime", false);
        if (getIntent().getStringExtra("tmdb") != null) t.tmdb = getIntent().getStringExtra("tmdb");
        if (t.name == null) t.name = "";
        super.onCreate(state);
        // Fetch Cinemeta details + TMDB Cast/Metadata in parallel!
        App.io.execute(() -> {
            if (options().isEmpty() || Sources.added(Sources.DEEPLINKS).isEmpty()) {
                try { Sources.migrate(); Sources.ensureDefaults(); } catch (Throwable ignored) { }
            }
            if (t.id != null && t.id.startsWith("tt")) Catalog.fill(t);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (t.series() && Catalog.seasons(t) > 0 && season > Catalog.seasons(t)) season = 1;
                refocus = true;
                build();
                if (getIntent().getBooleanExtra("autoPlay", false) && !autoPlayDone) {
                    autoPlayDone = true;
                    int s = getIntent().getIntExtra("season", 0), e = getIntent().getIntExtra("episode", 0);
                    Catalog.Episode pickEp = null;
                    if (t.series() && s > 0 && e > 0) {
                        for (Catalog.Episode ep : t.episodes) if (ep.season == s && ep.number == e) { pickEp = ep; break; }
                    }
                    watchWithAd(pickEp);
                }
            });
        });
        App.io.execute(() -> {
            HannuTmdb.Details d = HannuTmdb.fetchFullDetails(t.id, t.tmdb, t.name, t.series());
            if (d == null) return;
            if ((t.id == null || !t.id.startsWith("tt")) && d.imdbId.startsWith("tt")) t.id = d.imdbId;
            if (t.tmdb == null || t.tmdb.isEmpty()) t.tmdb = String.valueOf(d.tmdbId);
            if ((t.overview == null || t.overview.isEmpty()) && !d.overview.isEmpty()) t.overview = d.overview;
            if ((t.year == null || t.year.isEmpty() || t.year.equals("null")) && !d.year.isEmpty()) t.year = d.year;
            if ((t.rating == null || t.rating.isEmpty()) && !d.rating.isEmpty()) t.rating = d.rating;
            if ((t.runtime == null || t.runtime.isEmpty()) && !d.runtime.isEmpty()) t.runtime = d.runtime;
            if ((t.genres == null || t.genres.isEmpty()) && !d.genresText.isEmpty()) t.genres = d.genresText;
            if ((t.poster == null || t.poster.isEmpty() || t.poster.equals("null")) && !d.poster.isEmpty()) t.poster = d.poster;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                tmdbDetails = d;
                build();
            });
        });
    }

    @Override protected void onResume() {
        refocus = focusKey == null && focusPath == null;   // back from a site: the focus returns to the card it left (Home.restoreFocus), not to Watch
        super.onResume();
    }

    @Override void build() {
        if (bannerView != null && bannerView.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) bannerView.getParent()).removeView(bannerView);
        }
        col.removeAllViews();
        firstCard = null;
        nextPage = null;

        LinearLayout hero = new LinearLayout(this);
        int w = App.tv ? 190 : 112;
        FrameLayout poster = new FrameLayout(this);
        poster.setBackground(rounded(colorFor(t.name), dp(12)));
        poster.setClipToOutline(true);
        TextView letter = text(t.name.isEmpty() ? "?" : t.name.substring(0, 1).toUpperCase(), 40, 0x55FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        poster.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.addView(img, new FrameLayout.LayoutParams(-1, -1));
        if (!t.poster.isEmpty() && !t.poster.equals("null")) {
            Bitmap seen = anySize(t.poster);   // the list's card had it: shown at once, the sharper size follows
            if (seen != null) show(img, seen, letter);
            loadImage(img, t.poster, letter);
        }
        hero.addView(poster, new LinearLayout.LayoutParams(dp(w), dp(w * 3 / 2)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(u(24, 14), 0, 0, 0);
        TextView name = text(t.name, sp(30, 21), TEXT, true);
        name.setMaxLines(3);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);
        List<String> meta = new ArrayList<>();
        if (!t.year.isEmpty() && !t.year.equals("null")) meta.add(t.year);
        if (!t.runtime.isEmpty()) meta.add(t.runtime);
        if (!t.rating.isEmpty()) meta.add("★ " + t.rating);
        TextView line = text(String.join("  ·  ", meta), sp(15, 13), MUTED, false);
        line.setPadding(0, dp(6), 0, 0);
        info.addView(line);
        if (!t.genres.isEmpty()) {
            TextView genres = text(t.genres, sp(14, 12), MUTED, false);
            genres.setPadding(0, dp(3), 0, 0);
            info.addView(genres);
        }
        if (App.tv) {
            TextView overview = text(t.overview, 15, TEXT, false);
            overview.setPadding(0, dp(12), 0, 0);
            overview.setMaxLines(6);
            overview.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(overview);
        }
        hero.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        // The title's wide picture runs edge to edge behind the top of the page and fades into it
        FrameLayout top = new FrameLayout(this);
        String art = Catalog.backdrop(t);
        if (art.isEmpty() && tmdbDetails != null && !tmdbDetails.backdrop.isEmpty()) art = tmdbDetails.backdrop;
        int lead = col.getPaddingTop() + (art.isEmpty() ? 0 : u(10, 10));   // room above the poster
        int tall = lead + dp(w * 3 / 2) + u(8, 6);   // the picture is as tall as the poster and its margins, no more
        if (!art.isEmpty()) {
            ImageView back = new ImageView(this);
            back.setScaleType(ImageView.ScaleType.CENTER_CROP);
            top.addView(back, new FrameLayout.LayoutParams(-1, tall));
            loadImage(back, art, null, 1280);
            int clear = BG & 0xFFFFFF;
            View fade = new View(this);
            fade.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{clear | 0x80000000, clear | 0xB3000000, BG}));
            top.addView(fade, new FrameLayout.LayoutParams(-1, tall));
        }
        hero.setPadding(side, lead, side, 0);
        top.addView(hero);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.setMargins(-side, -col.getPaddingTop(), -side, 0);
        col.addView(top, tl);

        if (!App.tv && !t.overview.isEmpty()) {
            TextView overview = text(t.overview, 13, TEXT, false);
            overview.setPadding(0, dp(6), 0, dp(2));
            col.addView(overview);
        }
        // Who made it and who is in it, where it is from, awards, and for a series whether it still runs and how much there is
        List<String[]> facts = new ArrayList<>();
        if (!t.cast.isEmpty()) facts.add(new String[]{App.t(R.string.title_cast), t.cast});
        if (!t.director.isEmpty()) facts.add(new String[]{App.t(R.string.title_director), t.director});
        else if (!t.writer.isEmpty()) facts.add(new String[]{App.t(R.string.title_writer), t.writer});
        if (t.series() && !t.episodes.isEmpty()) {
            int n = Catalog.seasons(t);
            String size = App.t(n == 1 ? R.string.title_size_one : R.string.title_size, n, t.episodes.size());
            facts.add(new String[]{App.t(R.string.title_show), t.status.isEmpty() ? size : size + "  ·  " + t.status});
        }
        if (!t.country.isEmpty()) facts.add(new String[]{App.t(R.string.title_country), t.country});
        if (!t.awards.isEmpty()) facts.add(new String[]{App.t(R.string.title_awards), t.awards});
        if (!facts.isEmpty()) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(0, u(12, 8), 0, 0);
            for (String[] f : facts) {
                android.text.SpannableStringBuilder fact = new android.text.SpannableStringBuilder(f[0] + "   ");
                fact.setSpan(new android.text.style.ForegroundColorSpan(MUTED), 0, f[0].length(), 0);
                fact.append(f[1]);
                TextView v = text("", sp(14, 12), TEXT, false);
                v.setText(fact);
                v.setMaxLines(2);
                v.setEllipsize(TextUtils.TruncateAt.END);
                v.setPadding(0, dp(2), 0, dp(2));
                box.addView(v);
            }
            info.addView(box);   // beside the poster, not a block of its own under it
        }

        List<Sites.Site> sites = options();
        Sites.Site site = chosen();
        pickedUrl = site == null ? null : site.url;
        int chosenNum = 1;
        if (site != null) {
            for (int i = 0; i < sites.size(); i++) {
                if (Sites.same(sites.get(i).url, site.url)) { chosenNum = i + 1; break; }
            }
        }

        // Centered Animated "Watch Now" Hero CTA (right in the middle between Details & Cast/Servers!)
        LinearLayout heroCtaWrap = new LinearLayout(this);
        heroCtaWrap.setOrientation(LinearLayout.VERTICAL);
        heroCtaWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        heroCtaWrap.setClipChildren(false);
        heroCtaWrap.setPadding(0, u(14, 12), 0, u(10, 8));

        TextView watch = text(site == null ? App.t(R.string.title_no_site) : ("Watch Now  ·  Server " + chosenNum), sp(17, 16), 0xFFFFFFFF, true);
        watch.setGravity(Gravity.CENTER);
        watch.setPadding(dp(30), dp(13), dp(30), dp(13));
        icon(watch, R.drawable.ic_pb_play);
        android.graphics.drawable.GradientDrawable watchBg = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFFFF2E55, 0xFFFF5E3A});
        watchBg.setCornerRadius(dp(28));
        watch.setBackground(watchBg);
        watch.setElevation(dp(8));
        focusable(watch, dp(28));
        watch.setOnClickListener(v -> {
            v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(90).withEndAction(() -> {
                v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                watchWithAd(null);
            }).start();
        });
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-2, -2);
        wlp.bottomMargin = dp(10);
        heroCtaWrap.addView(watch, wlp);

        // Smooth continuous breathing pulse animation on "Watch Now"
        if (watchPulseX != null) watchPulseX.cancel();
        if (watchPulseY != null) watchPulseY.cancel();
        watchPulseX = android.animation.ObjectAnimator.ofFloat(watch, "scaleX", 1f, 1.045f, 1f);
        watchPulseY = android.animation.ObjectAnimator.ofFloat(watch, "scaleY", 1f, 1.045f, 1f);
        watchPulseX.setDuration(1700);
        watchPulseY.setDuration(1700);
        watchPulseX.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        watchPulseY.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        watchPulseX.start();
        watchPulseY.start();

        // Secondary centered pills: My List + Share + Trailer
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.setClipChildren(false);
        TextView list = chip(null);
        boolean mine = Catalog.isMine(t.id);
        list.setText(bare(App.t(mine ? R.string.title_in_list : R.string.title_add_list)));
        icon(list, mine ? R.drawable.ic_p_check : R.drawable.ic_add);
        list.setOnClickListener(v -> { toast(App.t(Catalog.toggleMine(t) ? R.string.title_added : R.string.title_removed)); rebuild(); });
        buttons.addView(list);

        TextView shareBtn = chip(v -> HannuTmdb.shareTitle(this, t.name, t.id, t.tmdb, t.series(), season, 0));
        shareBtn.setText("Share");
        shareBtn.setCompoundDrawablesRelative(HannuTmdb.shareIcon(this, shareBtn.getCurrentTextColor()), null, null, null);
        shareBtn.setCompoundDrawablePadding(dp(8));
        shareBtn.setGravity(Gravity.CENTER_VERTICAL);
        buttons.addView(shareBtn);

        if (t.trailer.matches("[\\w-]{6,20}")) {
            TextView trailer = chip(v -> {
                String link = "https://www.youtube.com/watch?v=" + t.trailer;
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)));
                } catch (android.content.ActivityNotFoundException e) {
                    startActivity(WebActivity.open(this, "YouTube", "https://www.youtube.com", link));
                }
            });
            trailer.setText(App.t(R.string.title_trailer));
            icon(trailer, R.drawable.ic_movie);
            buttons.addView(trailer);
        }
        heroCtaWrap.addView(buttons);
        col.addView(heroCtaWrap);

        // Full Circular Cast Carousel directly on Detail Sheet (tap any actor -> all their movies & series!)
        if (tmdbDetails != null && !tmdbDetails.cast.isEmpty()) {
            col.addView(HannuTmdb.buildCastStrip(this, tmdbDetails.cast, false));
        }
        if (bannerView == null) bannerView = AdsterraBanner.create(this);
        else if (bannerView.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) bannerView.getParent()).removeView(bannerView);
        col.addView(bannerView);
        if (firstCard == null) firstCard = watch;

        if (sites.isEmpty()) sourcesNote(Sources.SITES);
        if (!sites.isEmpty()) {
            col.addView(heading(App.t(R.string.title_watch_heading, "").split("\u00B7")[0].trim()));
            if (t.series()) {
                LinearLayout row = row();
                for (int i = 0; i < sites.size(); i++) row.addView(siteCard(sites.get(i), true, i + 1));
            } else {
                Grid grid = new Grid(col);
                for (Sites.Site s : sites) grid.add(s);
                cardW = App.tv ? 220 : 156;
            }
        }
        if (t.series() && !t.episodes.isEmpty()) episodes();
        if (!slidIn) {
            slidIn = true;
            col.setTranslationY(dp(260));
            col.setAlpha(0f);
            col.animate().translationY(0f).alpha(1f).setDuration(360)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2.0f)).start();
        }
        if (App.tv && refocus && !watch.requestFocus()) col.post(watch::requestFocus);
        refocus = false;
    }

    void episodes() {
        col.addView(heading(App.t(R.string.title_episodes)));
        LinearLayout seasons = new LinearLayout(this);
        seasons.setClipChildren(false);
        for (int s = 1; s <= Catalog.seasons(t); s++) {
            final int n = s;
            TextView c = chip(v -> { season = n; shownEps = PAGE; rebuild(); });
            c.setText(App.t(R.string.title_season, s));
            c.setTextColor(s == season ? 0xFFFFFFFF : TEXT);
            c.setBackground(rounded(s == season ? ACCENT : CARD, dp(22)));
            focusable(c, dp(22));
            seasons.addView(c);
        }
        android.widget.HorizontalScrollView sc = new android.widget.HorizontalScrollView(this);
        sc.setHorizontalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(-slack, 0, -slack, 0);
        sc.setLayoutParams(lp);
        sc.setPadding(slack, 0, slack, dp(6));
        sc.addView(seasons);
        col.addView(sc);

        // A page of episodes at a time: a daily soap has 2000 in one season, and a row (with its picture) for each ran the device out of memory.
        // The next page is added below as the page is scrolled to its end (no button: it took the remote's focus away when it went).
        addEpisodes(0, shownEps);
        moreEpisodes();
    }

    /** Adds the rows for episodes [from, to) of the open season. */
    void addEpisodes(int from, int to) {
        int n = 0;
        for (Catalog.Episode e : t.episodes) {
            if (e.season != season) continue;
            if (n >= to) break;
            if (n++ < from) continue;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(u(12, 8), u(10, 7), u(14, 10), u(10, 7));
            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(rounded(colorFor(e.title), dp(8)));
            thumb.setClipToOutline(true);
            if (!e.thumb.isEmpty()) loadImage(thumb, e.thumb, null, dp(App.tv ? 160 : 100));
            row.addView(thumb, new LinearLayout.LayoutParams(dp(App.tv ? 160 : 100), dp(App.tv ? 90 : 56)));
            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setPadding(u(16, 10), 0, 0, 0);
            TextView title = text(e.number + "  " + (e.title.isEmpty() ? App.t(R.string.title_episode, e.number) : e.title), sp(16, 14), TEXT, true);
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(title);
            if (!e.overview.isEmpty()) {
                TextView o = text(e.overview, sp(13, 12), MUTED, false);
                o.setMaxLines(2);
                o.setEllipsize(TextUtils.TruncateAt.END);
                o.setPadding(0, dp(2), 0, 0);
                text.addView(o);
            }
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.bottomMargin = dp(8);
            row.setLayoutParams(rp);
            row.setBackground(rounded(CARD, dp(14)));
            focusable(row, dp(14));
            row.setOnClickListener(v -> watch(e));
            col.addView(row);
        }
    }

    /** If the open season has more episodes than are shown, the next page is added when the page is scrolled near its end. */
    void moreEpisodes() {
        int inSeason = 0;
        for (Catalog.Episode e : t.episodes) if (e.season == season) inSeason++;
        if (inSeason <= shownEps) return;
        int openSeason = season;
        nextPage = () -> {
            if (season != openSeason) return;
            int from = shownEps;
            shownEps += PAGE;
            addEpisodes(from, shownEps);
            moreEpisodes();
        };
        page.postDelayed(this::nearEnd, 300);
    }

    /**
     * The sites for this kind of title: your favorites first (all of them, anime too: you added them), then the sources' sites.
     * Anime gets only dedicated anime sites from the sources, and the TV ones only if there are none.
     */
    /** Single unified source of truth for Server 1..30 directly from Sites.java + Sources.java across TitleActivity, PlayerActivity & StreamPreloader! */
    static List<Sites.Site> serverOptions(boolean isSeries, boolean isAnime) {
        List<Sites.Site> row = Sites.load().get(isAnime ? Cats.ANIME : isSeries ? Cats.TV : Cats.MOVIES);
        if (isAnime && row != null) {
            List<Sites.Site> only = new ArrayList<>();
            for (Sites.Site s : row) if (s.group.toLowerCase(java.util.Locale.ROOT).contains("anime")) only.add(s);
            if (!only.isEmpty()) row = only;
        }
        if (isAnime && (row == null || row.isEmpty())) row = Sites.load().get(Cats.TV);
        if (row != null) {
            String kind = isAnime ? "anime" : isSeries ? "tv" : "movie";
            row = new ArrayList<>(row);
            row.sort(java.util.Comparator.comparing(s -> !Sites.hasLink(s.url, kind)));
        }
        List<Sites.Site> out = new ArrayList<>();
        out.addAll(Sites.favorites());
        if (row != null) for (Sites.Site s : row) if (!Sites.has(out, s.url) && out.size() < 30) out.add(s);
        return out;
    }

    List<Sites.Site> options() {
        return serverOptions(t.series(), t.anime);
    }

    /** ALWAYS starts from Server 1 by default on every movie/series; auto-switches during the 15s Ad if needed. */
    Sites.Site chosen() {
        List<Sites.Site> options = options();
        return options.isEmpty() ? null : options.get(0);
    }

    /** Tapping a specific server card starts on that server (and still auto-switches during the 15s Ad if it fails). */
    @Override void openSite(Sites.Site s) {
        if (s == null) return;
        pickedUrl = s.url;
        adShownThisTitle = false;
        watchOnSite(s, null);
    }

    String pickedUrl;

    @Override boolean picked(Sites.Site s) {
        return pickedUrl != null && Sites.same(s.url, pickedUrl);
    }

    android.content.Intent titleIntent(Sites.Site s) {
        String link = Sites.deeplink(s.url, t);
        android.content.Intent in = WebActivity.open(this, s.name, s.url, link != null ? link : s.url).putExtra("stealth", true);
        return link != null ? in.putExtra("play", !t.series()) : in.putExtra("q", t.name).putExtra("year", t.year);
    }

    /** Always shows the 15-second ad (used by Watch button and every Server 1/2/3... card click). */
    void watchWithAd(Catalog.Episode e) {
        adShownThisTitle = false;
        watch(e);
    }

    void watch(Catalog.Episode e) {
        watchOnSite(chosen(), e);
    }

    void watchOnSite(Sites.Site s, Catalog.Episode e) {
        if (s == null) {
            if (Sources.added(Sources.SITES).isEmpty()) openSources();
            toast(App.t(Sources.added(Sources.SITES).isEmpty() ? R.string.sources_none : R.string.title_no_site_toast));
            return;
        }
        if (e == null && t.series()) {
            List<int[]> all = new ArrayList<>();
            for (Catalog.Episode x : t.episodes) all.add(new int[]{x.season, x.number});
            int[] at = History.resume(History.list(), t.name, all);
            for (Catalog.Episode x : t.episodes)
                if (at != null ? x.season == at[0] && x.number == at[1] : e == null || x.season < e.season || (x.season == e.season && x.number < e.number)) e = x;
        }
        android.content.Intent next = withTitle(titleIntent(s))
            .putExtra("forceServer1", s == chosen())
            .putExtra("season", e == null ? 0 : e.season)
            .putExtra("episode", e == null ? 0 : e.number);
        boolean adsOn = getIntent().getBooleanExtra("adsEnabled", true) && HannuConfig.adsEnabled();
        if (adsOn && !adShownThisTitle) {
            adShownThisTitle = true;
            AdActivity.launch(this, next);
        } else {
            startActivity(next);
        }
    }

    // What the native player needs to look up subtitles for this title
    android.content.Intent withTitle(android.content.Intent in) {
        return in.putExtra("imdb", t.id).putExtra("series", t.series()).putExtra("name", t.name).putExtra("poster", t.poster)
            .putExtra("tmdb", t.tmdb).putExtra("anime", t.anime).putExtra("year", t.year);
    }
}
