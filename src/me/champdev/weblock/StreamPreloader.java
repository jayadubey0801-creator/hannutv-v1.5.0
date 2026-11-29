package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.content.MutableContextWrapper;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Unified Full-Parity Server & Sub-Server Engine for HANNUTV:
 * - Pulls 100% of its Server 1..30 list, deeplinks, domain-move matching (Sites.same), and @late hooks
 *   directly from the updated Sites.java + Sources.java!
 * - Mounts its WebView inside a real MATCH_PARENT x MATCH_PARENT background layer in AdActivity &
 *   PlayerActivity (behind opaque UI) so Chromium runs with 100% WebActivity parity.
 * - Keeps the live page WebView paused (just like WebActivity does!) after capturing a stream, so BOTH
 *   All 30 Site Servers (Server 1..30) AND in-page Quick Source Streams / Page Quality / Sub-Dub work
 *   100% in-place inside PlayerActivity without ever opening a duplicate player!
 */
final class StreamPreloader {
    private static final String TAG = "StreamPreloader";
    private static final long AUTO_SERVER_TIMEOUT_MS = 8500L;
    private static final long AUTO_SEARCH_TIMEOUT_MS = 11500L;
    private static final long MANUAL_SERVER_TIMEOUT_MS = 18000L;
    private static final long MANUAL_SEARCH_TIMEOUT_MS = 22000L;
    private static final long PAGE_CLICK_TIMEOUT_MS = 14000L;
    private static final long EXO_STALL_TIMEOUT_MS = 7500L;
    private static final int MAX_AUTO_SERVERS = 10;

    interface StatusListener {
        void onStatus(String message, boolean ready);
    }

    interface ReadyCallback {
        void onStreamReady(HotResult result);
        void onAllFailed(String message);
    }

    static final class HotResult {
        final String url;
        final boolean dash;
        final String headersJson;
        final ArrayList<String> subs;
        final String siteName;
        final String siteUrl;
        final String pageTitle;
        final String pageUrl;
        final String poster;
        final int serverNumber;
        final Map<String, String[]> pageServers;
        final Map<String, String[]> pageQualities;
        final Map<String, String[]> pageAudios;
        ExoPlayer hotPlayer;
        MediaItem.Builder hotMediaItem;
        List<MediaItem.SubtitleConfiguration> hotSubList;
        SpeechMeter hotMeter;
        long hotResumeMs;
        boolean playerReady;

        HotResult(String url, boolean dash, String headersJson, ArrayList<String> subs,
                  String siteName, String siteUrl, String pageTitle, String pageUrl, String poster,
                  int serverNumber,
                  Map<String, String[]> ps, Map<String, String[]> pq, Map<String, String[]> pa) {
            this.url = url;
            this.dash = dash;
            this.headersJson = headersJson;
            this.subs = subs;
            this.siteName = siteName;
            this.siteUrl = siteUrl;
            this.pageTitle = pageTitle;
            this.pageUrl = pageUrl;
            this.poster = poster;
            this.serverNumber = serverNumber;
            this.pageServers = new LinkedHashMap<>(ps);
            this.pageQualities = new LinkedHashMap<>(pq);
            this.pageAudios = new LinkedHashMap<>(pa);
        }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int sessionGen = 0;

    private static Intent baseIntent;
    private static final class TargetServer {
        final String name, url;
        final int num;
        TargetServer(String name, String url, int num) { this.name = name; this.url = url; this.num = num; }
    }
    private static final List<TargetServer> queue = new ArrayList<>();
    private static int queueIdx = 0;
    private static boolean autoFailover = true;

    private static ViewGroup activeHost;
    private static MutableContextWrapper headlessCtx;
    private static WebView headless;
    private static Sniffer sniffer;
    private static String frameHook;
    private static String pendingQuery, pendingPick;
    private static int searchTries;
    private static int[] pendingEpAfterLoad;
    private static boolean holdForEpisode, episodeFound;
    private static TargetServer curSite;
    private static int curServerNum;
    private static String curPageUrl = "", curPageTitle = "", curPoster = "";
    private static final Map<String, String[]> pServers = new LinkedHashMap<>(), pQualities = new LinkedHashMap<>(), pAudios = new LinkedHashMap<>();
    private static int scanGen = 0, listsGen = 0;
    private static volatile boolean scanDone = false;
    private static volatile boolean handoffWaiting = false;
    private static Runnable handoffTask;

    private static volatile boolean running;
    private static volatile boolean failedAll;
    private static volatile String lastStatus = "";
    private static HotResult readyResult;
    private static StatusListener statusListener;
    private static ReadyCallback readyCallback;
    private static Runnable pageMenusListener;

    private static Runnable serverTimeoutTask;
    private static Runnable warmPauseTask;
    private static Runnable exoStallTimeoutTask;

    /** Ultra-fast ExoPlayer LoadControl tuned for instant 0.35s playback start & smooth seeking. */
    static DefaultLoadControl fastLoadControl() {
        int bytes = PlayerStats.bufferBytes(Runtime.getRuntime().maxMemory());
        return new DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 60000, 350, 750)
            .setBackBuffer(15000, true)
            .setTargetBufferBytes(bytes)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build();
    }

    /** Creates an invisible full-screen background host container (place at index 0 behind opaque UI!). */
    static FrameLayout createHostContainer(Context c) {
        FrameLayout host = new FrameLayout(c) {
            @Override public boolean onInterceptTouchEvent(MotionEvent ev) { return true; }
            @Override public boolean onTouchEvent(MotionEvent ev) { return false; }
        };
        host.setFocusable(false);
        host.setFocusableInTouchMode(false);
        host.setClickable(false);
        host.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return host;
    }

    /** Mounts the live extractor WebView into the active screen's full-size host so Chromium renders at full viewport size! */
    static void attachHost(ViewGroup host) {
        if (host == null) return;
        activeHost = host;
        if (headless != null) {
            mountWebViewToActiveHost(headless);
        }
    }

    /** Safely detaches the host when an Activity is destroyed (never leaks Activity window!). */
    static void detachHost(ViewGroup host) {
        if (host == null) return;
        if (headless != null && headless.getParent() == host) {
            try { host.removeView(headless); } catch (Throwable ignored) { }
            if (headlessCtx != null && App.app != null) {
                try { headlessCtx.setBaseContext(App.app); } catch (Throwable ignored) { }
            }
        }
        if (activeHost == host) activeHost = null;
    }

    private static void mountWebViewToActiveHost(WebView wv) {
        if (wv == null || activeHost == null) return;
        try {
            if (wv.getParent() != activeHost) {
                if (wv.getParent() instanceof ViewGroup) {
                    ((ViewGroup) wv.getParent()).removeView(wv);
                }
                if (headlessCtx != null && activeHost.getContext() != null) {
                    headlessCtx.setBaseContext(activeHost.getContext());
                }
                wv.setVisibility(View.VISIBLE);
                wv.setAlpha(1f);
                wv.setFocusable(false);
                wv.setFocusableInTouchMode(false);
                activeHost.addView(wv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            if (running) {
                wv.onResume();
                wv.resumeTimers();
            }
        } catch (Throwable t) {
            Log.w(TAG, "mountWebViewToActiveHost: " + t.getMessage());
        }
    }

    static boolean isStealthWebIntent(Intent in) {
        if (in == null || in.getComponent() == null) return false;
        if (!WebActivity.class.getName().equals(in.getComponent().getClassName())) return false;
        return in.getBooleanExtra("stealth", false)
            || in.getBooleanExtra("play", false)
            || in.getStringExtra("q") != null
            || (in.getStringExtra("imdb") != null && !in.getStringExtra("imdb").isEmpty());
    }

    static boolean isActive() { return running || readyResult != null || failedAll; }
    static boolean isRunning() { return running; }
    static boolean isFailedAll() { return failedAll; }
    static boolean hasReady() { return readyResult != null; }
    static boolean hasLivePage() { return headless != null && curSite != null; }
    static String statusText() { return lastStatus; }
    static Intent activeBaseIntent() { return baseIntent; }
    static String liveSiteUrl() { return curSite != null ? curSite.url : ""; }
    static Map<String, String[]> liveServers() { return pServers; }
    static Map<String, String[]> liveQualities() { return pQualities; }
    static Map<String, String[]> liveAudios() { return pAudios; }

    static void setPageMenusListener(Runnable r) {
        pageMenusListener = r;
    }

    static void setStatusListener(StatusListener l) {
        statusListener = l;
        if (l != null && !lastStatus.isEmpty()) {
            main.post(() -> l.onStatus(lastStatus, readyResult != null));
        }
    }

    static void attachReadyCallback(ReadyCallback cb) {
        readyCallback = cb;
        if (cb == null) return;
        if (readyResult != null) {
            HotResult r = readyResult;
            readyResult = null;
            running = false;
            main.post(() -> cb.onStreamReady(r));
        } else if (failedAll) {
            main.post(() -> cb.onAllFailed("Change your server"));
        }
    }

    static HotResult claimReadyResult() {
        HotResult r = readyResult;
        readyResult = null;
        if (r != null) {
            running = false;
            if (warmPauseTask != null) { main.removeCallbacks(warmPauseTask); warmPauseTask = null; }
            cancelExoStallTimeout();
        }
        return r;
    }

    /** Starts background preloading from Server 1 with automatic failover during the 15-second Ad! */
    static void startForWebIntent(Context ctx, Intent webIntent) {
        if (ctx == null || webIntent == null) return;
        main.post(() -> {
            cancelAllInternal(true, false);
            final int gen = ++sessionGen;
            baseIntent = new Intent(webIntent);
            autoFailover = true;
            running = true;
            failedAll = false;
            readyResult = null;
            queue.clear();
            queueIdx = 0;

            startQueueEnsuringDefaults(gen, webIntent, null, 0, true);
        });
    }

    /** Switches to ANY Site Server (1..30) directly inside PlayerActivity using the EXACT same engine as outside! */
    static void switchServerDirect(Context ctx, Intent metaIntent, Sites.Site targetSite, int serverNum, boolean allowAutoFailover, ReadyCallback cb) {
        if (ctx == null || metaIntent == null || targetSite == null) return;
        main.post(() -> {
            cancelAllInternal(true, false);
            final int gen = ++sessionGen;
            baseIntent = new Intent(metaIntent);
            // CRITICAL: Always clear stale URL from previous server so Sites.deeplink() builds the fresh server link!
            baseIntent.removeExtra("url");
            baseIntent.putExtra("site", targetSite.name);
            baseIntent.putExtra("siteUrl", targetSite.url);
            autoFailover = allowAutoFailover;
            readyCallback = cb;
            running = true;
            failedAll = false;
            readyResult = null;
            queue.clear();
            queueIdx = 0;

            startQueueEnsuringDefaults(gen, baseIntent, targetSite, serverNum, false);
        });
    }

    /** Clicks an in-page sub-server (Edge, Prism, Comet, Flux...), page quality, or Sub/Dub directly inside the paused WebView! */
    static void clickPageOption(String key, String kind, String label, ReadyCallback cb) {
        if (key == null || key.isEmpty()) {
            if (cb != null) main.post(() -> cb.onAllFailed("Server unavailable"));
            return;
        }
        main.post(() -> {
            if (headless == null || sniffer == null || curSite == null) {
                if (cb != null) cb.onAllFailed("Page closed");
                return;
            }
            final int gen = sessionGen;
            cancelServerTimeout();
            cancelHandoffWait();
            cancelExoStallTimeout();
            if (warmPauseTask != null) { main.removeCallbacks(warmPauseTask); warmPauseTask = null; }
            if (readyResult != null) { releaseHotPlayer(readyResult); readyResult = null; }

            readyCallback = cb;
            running = true;
            failedAll = false;
            autoFailover = false;

            if ("a".equals(kind) && label != null && !label.isEmpty()) {
                String siteKey = WebActivity.siteOf(String.valueOf(Uri.parse(curSite.url).getHost()));
                App.prefs.edit().putString("siteAudio:" + siteKey, label).apply();
                for (Map.Entry<String, String[]> e : pAudios.entrySet()) {
                    e.getValue()[1] = e.getKey().equals(key) ? "1" : "";
                }
            } else if ("q".equals(kind)) {
                for (Map.Entry<String, String[]> e : pQualities.entrySet()) {
                    e.getValue()[1] = e.getKey().equals(key) ? "1" : "";
                }
            } else {
                for (Map.Entry<String, String[]> e : pServers.entrySet()) {
                    e.getValue()[1] = e.getKey().equals(key) ? "1" : "";
                }
            }

            emitStatus("Switching to " + (label == null || label.isEmpty() ? "stream" : label) + "...", false);
            mountWebViewToActiveHost(headless);
            headless.onResume();
            headless.resumeTimers();
            sniffer.fresh();
            headless.evaluateJavascript("postMessage({fp:'release'},'*')", null);
            headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(key)
                + ",kind:" + JSONObject.quote(kind == null ? "s" : kind)
                + ",label:" + JSONObject.quote(label == null ? "" : label) + "},'*')", null);

            serverTimeoutTask = () -> {
                if (gen != sessionGen || !running || readyResult != null) return;
                Log.w(TAG, "Page option click timed out (" + label + ")");
                pauseHeadlessQuietly();
                running = false;
                if (readyCallback != null) {
                    ReadyCallback rcb = readyCallback;
                    readyCallback = null;
                    rcb.onAllFailed("Change your server");
                }
            };
            main.postDelayed(serverTimeoutTask, PAGE_CLICK_TIMEOUT_MS);
        });
    }

    private static void startQueueEnsuringDefaults(final int gen, final Intent in, final Sites.Site explicitFirst, final int explicitNum, final boolean initialLoadingMsg) {
        boolean isAnime = in.getBooleanExtra("anime", false);
        boolean isSeries = in.getBooleanExtra("series", false) || in.getIntExtra("episode", 0) > 0;
        if (TitleActivity.serverOptions(isSeries, isAnime).isEmpty() || Sources.added(Sources.DEEPLINKS).isEmpty()) {
            emitStatus("Loading server list...", false);
            App.io.execute(() -> {
                try { Sources.migrate(); Sources.ensureDefaults(); } catch (Throwable ignored) { }
                main.post(() -> {
                    if (gen != sessionGen) return;
                    launchBuiltQueue(gen, in, explicitFirst, explicitNum, initialLoadingMsg);
                });
            });
            return;
        }
        launchBuiltQueue(gen, in, explicitFirst, explicitNum, initialLoadingMsg);
    }

    private static void launchBuiltQueue(int gen, Intent in, Sites.Site explicitFirst, int explicitNum, boolean initialLoadingMsg) {
        buildServerQueue(in, explicitFirst, explicitNum);
        if (queue.isEmpty()) {
            markAllFailed(gen);
            return;
        }
        emitStatus((initialLoadingMsg ? "Loading Server " : "Connecting to Server ") + queue.get(0).num + "...", false);
        tryNextServer(gen);
    }

    private static void buildServerQueue(Intent in, Sites.Site explicitFirst, int explicitNum) {
        boolean isAnime = in.getBooleanExtra("anime", false);
        boolean isSeries = in.getBooleanExtra("series", false) || in.getIntExtra("episode", 0) > 0;
        String wantSiteUrl = explicitFirst != null ? explicitFirst.url : String.valueOf(in.getStringExtra("siteUrl"));
        if ("null".equals(wantSiteUrl)) wantSiteUrl = "";

        // Exact unified Server 1..30 list directly from Sites.java + Sources.java via TitleActivity.serverOptions()!
        List<Sites.Site> all = TitleActivity.serverOptions(isSeries, isAnime);

        boolean forceS1 = explicitFirst == null && in.getBooleanExtra("forceServer1", false);
        int startIdx = forceS1 ? 0 : -1;
        if (startIdx < 0 && !wantSiteUrl.isEmpty()) {
            for (int i = 0; i < all.size(); i++) {
                if (Sites.same(all.get(i).url, wantSiteUrl)) { startIdx = i; break; }
            }
        }
        if (explicitFirst != null) {
            queue.add(new TargetServer(explicitFirst.name, explicitFirst.url, explicitNum > 0 ? explicitNum : (startIdx >= 0 ? startIdx + 1 : 1)));
        } else if (startIdx >= 0 && startIdx < all.size()) {
            Sites.Site s0 = all.get(startIdx);
            queue.add(new TargetServer(s0.name, s0.url, startIdx + 1));
        } else if (!all.isEmpty()) {
            Sites.Site s0 = all.get(0);
            queue.add(new TargetServer(s0.name, s0.url, 1));
        } else if (wantSiteUrl.startsWith("http")) {
            queue.add(new TargetServer(String.valueOf(in.getStringExtra("site")), wantSiteUrl, 1));
        }

        if (autoFailover) {
            for (int i = 0; i < all.size() && queue.size() < MAX_AUTO_SERVERS; i++) {
                Sites.Site s = all.get(i);
                boolean exists = false;
                for (TargetServer q : queue) if (Sites.same(q.url, s.url)) { exists = true; break; }
                if (!exists) {
                    queue.add(new TargetServer(s.name, s.url, i + 1));
                }
            }
        }
    }

    private static void tryNextServer(final int gen) {
        if (gen != sessionGen) return;
        destroyHeadless();
        cancelServerTimeout();
        cancelHandoffWait();

        if (queueIdx >= queue.size()) {
            markAllFailed(gen);
            return;
        }

        curSite = queue.get(queueIdx);
        curServerNum = curSite.num;
        queueIdx++;

        pServers.clear();
        pQualities.clear();
        pAudios.clear();
        scanGen = 0;
        listsGen = 0;
        scanDone = false;
        curPageUrl = "";
        curPageTitle = "";
        pendingEpAfterLoad = null;
        holdForEpisode = false;
        episodeFound = false;
        curPoster = baseIntent != null ? String.valueOf(baseIntent.getStringExtra("poster")) : "";
        if ("null".equals(curPoster)) curPoster = "";

        emitStatus(queueIdx == 1
            ? ("Connecting to Server " + curServerNum + "...")
            : ("Auto-switching to Server " + curServerNum + "..."), false);

        final TargetServer site = curSite;
        final Intent in = baseIntent;
        App.io.execute(() -> {
            ResolvedTarget rt = resolveTargetUrl(site, in);
            main.post(() -> {
                if (gen != sessionGen) return;
                loadInHeadless(gen, site, rt);
            });
        });
    }

    private static final class ResolvedTarget {
        String url;
        boolean needsSearch;
        int epSeason, epNumber;
        boolean needPressEpisode;
    }

    private static ResolvedTarget resolveTargetUrl(TargetServer site, Intent in) {
        ResolvedTarget out = new ResolvedTarget();
        out.url = site.url;
        if (in == null) return out;

        // Only reuse an explicit page URL if it came from Continue Watching on this exact same site (never a raw .m3u8/.mp4!)
        String origSiteUrl = in.getStringExtra("siteUrl");
        String origUrl = in.getStringExtra("url");
        if (origSiteUrl != null && Sites.same(origSiteUrl, site.url)
            && origUrl != null && origUrl.startsWith("http")
            && !Sites.same(origUrl, site.url)
            && WebActivity.sameSite(origUrl, site.url)
            && !origUrl.toLowerCase(Locale.ROOT).contains(".m3u8")
            && !origUrl.toLowerCase(Locale.ROOT).contains(".mpd")) {
            out.url = origUrl;
            return out;
        }

        Catalog.Title t = new Catalog.Title();
        t.id = String.valueOf(in.getStringExtra("imdb"));
        if ("null".equals(t.id)) t.id = "";
        t.tmdb = String.valueOf(in.getStringExtra("tmdb"));
        if ("null".equals(t.tmdb)) t.tmdb = "";
        t.name = Home.cleanDisplayTitle(in.getStringExtra("name"));
        if (t.name.isEmpty()) t.name = Home.cleanDisplayTitle(in.getStringExtra("title"));
        t.year = String.valueOf(in.getStringExtra("year"));
        if ("null".equals(t.year)) t.year = "";
        t.anime = in.getBooleanExtra("anime", false);
        t.type = (in.getBooleanExtra("series", false) || in.getIntExtra("episode", 0) > 0) ? "series" : "movie";

        // Auto-resolve missing TMDB or IMDb ID so EVERY server's Sites.deeplink() works identically to TitleActivity!
        if (t.tmdb.isEmpty() && (!t.id.isEmpty() || !t.name.isEmpty())) {
            int tid = HannuTmdb.resolveTmdbId(t.id, "", t.name, t.series());
            if (tid > 0) {
                t.tmdb = String.valueOf(tid);
                in.putExtra("tmdb", t.tmdb);
            }
        }
        if (!t.id.startsWith("tt") && !t.tmdb.isEmpty()) {
            try {
                String im = HannuTmdb.fetchImdbId(Integer.parseInt(t.tmdb), t.series());
                if (im != null && im.startsWith("tt")) {
                    t.id = im;
                    in.putExtra("imdb", im);
                }
            } catch (Exception ignored) { }
        }

        int season = in.getIntExtra("season", 0);
        int ep = in.getIntExtra("episode", 0);
        if (t.series() && ep > 0) {
            if (season <= 0) season = 1;
            Map<String, String> v = new HashMap<>();
            v.put("tmdb", t.tmdb);
            v.put("imdb", t.id.startsWith("tt") ? t.id : "");
            v.put("season", String.valueOf(season));
            v.put("episode", String.valueOf(ep));
            String audio = App.prefs.getString("siteAudio:" + WebActivity.siteOf(String.valueOf(Uri.parse(site.url).getHost())), "").toLowerCase(Locale.ROOT).contains("dub") ? "dub" : "sub";
            v.put("audio", audio);
            String link = null;
            if (t.anime && Sites.hasLink(site.url, "anime")) {
                if (t.episodes.isEmpty() && t.id.startsWith("tt")) Catalog.fill(t);
                v.putAll(Catalog.animeEntry(t, season, ep));
                link = Sites.link(site.url, "anime", v);
            }
            if (link == null) link = Sites.link(site.url, "episode", v);
            if (link != null) {
                out.url = link;
                return out;
            }
            // No direct episode URL pattern on this site -> open show page (or search) and press episode inside page!
            out.epSeason = season;
            out.epNumber = ep;
            out.needPressEpisode = true;
        }

        String dl = Sites.deeplink(site.url, t);
        if (dl != null) {
            out.url = dl;
        } else {
            out.url = site.url;
            out.needsSearch = !t.name.isEmpty();
        }
        return out;
    }

    private static void loadInHeadless(final int gen, final TargetServer site, final ResolvedTarget rt) {
        if (gen != sessionGen || App.app == null) return;
        try {
            final Sniffer localSniffer = sniffer = new Sniffer(
                () -> {
                    if (gen != sessionGen || headless == null) return;
                    scanDone = false;
                    scanGen++;
                    headless.evaluateJavascript("postMessage({fp:'servers',gen:" + scanGen + "},'*')", null);
                },
                () -> {
                    if (gen != sessionGen || holdForEpisode || !running) return;
                    // Give frame.js up to 850ms (or until scanDone) to report in-page sub-servers/qualities/Sub-Dub!
                    if (scanDone || !pServers.isEmpty()) {
                        onStreamCaptured(gen);
                    } else {
                        cancelHandoffWait();
                        handoffWaiting = true;
                        handoffTask = () -> {
                            handoffWaiting = false;
                            if (gen == sessionGen && running && !holdForEpisode) onStreamCaptured(gen);
                        };
                        main.postDelayed(handoffTask, 850L);
                    }
                }
            );

            String titleName = baseIntent != null ? Home.cleanDisplayTitle(baseIntent.getStringExtra("name")) : "";
            if (titleName.isEmpty() && baseIntent != null) titleName = Home.cleanDisplayTitle(baseIntent.getStringExtra("title"));
            pendingQuery = rt.needsSearch ? titleName : null;
            pendingPick = pendingQuery;
            searchTries = 0;
            pendingEpAfterLoad = rt.needPressEpisode ? new int[]{rt.epSeason, rt.epNumber} : null;
            holdForEpisode = rt.needPressEpisode;

            // Create WebView with MutableContextWrapper and MOUNT into active full-screen host!
            Context baseCtx = (activeHost != null && activeHost.getContext() != null) ? activeHost.getContext() : App.app;
            headlessCtx = new MutableContextWrapper(baseCtx);
            WebView wv = headless = new WebView(headlessCtx);

            // 100% IDENTICAL WebSettings to WebActivity — NEVER block CSS or images!
            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setSupportMultipleWindows(true);
            s.setLoadsImagesAutomatically(true);
            s.setBlockNetworkImage(false);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            s.setUserAgentString(AdWebHelper.cleanChromeUa(s.getUserAgentString()));
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(wv, true);

            // Always pick up fresh Sites.lateHosts() from deeplinks.json!
            try { frameHook = "window.__apLate=" + Sites.lateHosts() + ";" + Sites.readAll(App.app.getAssets().open("frame.js")); }
            catch (IOException ignored) { }
            if (frameHook != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(wv, frameHook, Collections.singleton("*"));
            }

            wv.addJavascriptInterface(new HeadlessBridge(gen, localSniffer), "AnantPlay");

            // Absorb pop-unders identically to WebActivity so they never steal clicks or block players!
            wv.setWebChromeClient(new WebChromeClient() {
                @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                    WebView dummy = new WebView(App.app);
                    dummy.setWebViewClient(new WebViewClient() {
                        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                            main.post(() -> { try { dummy.destroy(); } catch (Throwable ignored) { } });
                            return true;
                        }
                    });
                    ((WebView.WebViewTransport) resultMsg.obj).setWebView(dummy);
                    resultMsg.sendToTarget();
                    main.postDelayed(() -> { try { dummy.destroy(); } catch (Throwable ignored) { } }, 1500);
                    return true;
                }
            });

            wv.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    String u = r.getUrl().toString();
                    if (!r.isForMainFrame()) return false;
                    if (!u.startsWith("http://") && !u.startsWith("https://")) return true;
                    return !(r.isRedirect() || WebActivity.sameSite(u, v.getUrl()) || WebActivity.sameSite(u, site.url));
                }

                @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                    if (gen != sessionGen) return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                    String u = r.getUrl().toString();
                    localSniffer.request(u, r.getRequestHeaders());
                    // ONLY block known 3rd-party AdBlock hosts — NEVER block CSS, images, or disguised HLS chunks!
                    String host = r.getUrl().getHost();
                    if (host == null || r.isForMainFrame() || !AdBlock.enabled() || !AdBlock.blocked(host) || WebActivity.sameSite("https://" + host, site.url)) {
                        return null;
                    }
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                }

                @Override public void onPageStarted(WebView v, String u, Bitmap fav) {
                    if (gen != sessionGen || v != headless) return;
                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                }

                @Override public void doUpdateVisitedHistory(WebView v, String u, boolean reload) {
                    if (gen != sessionGen) return;
                    curPageUrl = u;
                    localSniffer.page(u);
                }

                @Override public void onPageFinished(WebView v, String u) {
                    if (gen != sessionGen || v != headless || !running) return;
                    curPageUrl = u;
                    curPageTitle = String.valueOf(v.getTitle());

                    // Cloudflare WARP block check (100% identical to WebActivity.cloudflareCheck!)
                    String key = WebActivity.siteOf(String.valueOf(Uri.parse(site.url).getHost()));
                    if (curPageTitle.startsWith("Attention Required") && !Warp.bypassed(key) && Warp.state == Warp.State.ON) {
                        Log.i(TAG, "Server " + curServerNum + " Cloudflare WARP block -> retrying DIRECT!");
                        Warp.setBypassed(key, true);
                        Warp.route(false, () -> { if (gen == sessionGen && v == headless) v.reload(); });
                        return;
                    }
                    String lowT = curPageTitle.toLowerCase(Locale.ROOT);
                    if (lowT.contains("404 not found") || lowT.contains("403 forbidden") || lowT.contains("access denied")) {
                        Log.w(TAG, "Server " + curServerNum + " returned " + curPageTitle + " -> switching!");
                        tryNextServer(gen);
                        return;
                    }

                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                    emitStatus("Loading stream on Server " + curServerNum + "...", false);

                    String q = pendingQuery;
                    if (q != null && searchTries++ < 4) {
                        runAutoSearch(v, q, false);
                    } else if (pendingPick != null && searchTries++ < 8) {
                        runAutoSearch(v, pendingPick, true);
                    } else if (pendingEpAfterLoad != null) {
                        int[] ep = pendingEpAfterLoad;
                        pendingEpAfterLoad = null;
                        main.postDelayed(() -> pressEpisode(gen, v, ep[0], ep[1]), 2200);
                    } else {
                        kickPlay(gen, v);
                    }
                }

                @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                    if (gen != sessionGen || !r.isForMainFrame() || !running) return;
                    if (String.valueOf(e.getDescription()).contains("ERR_ABORTED")) return;
                    Log.w(TAG, "Server " + curServerNum + " network error (" + e.getDescription() + ") -> next");
                    tryNextServer(gen);
                }

                @Override public void onReceivedSslError(WebView v, SslErrorHandler h, SslError err) {
                    h.proceed();
                }
            });

            // Mount into real full-screen window host BEFORE loading!
            mountWebViewToActiveHost(wv);

            // Wait for WARP to settle AND apply route BEFORE calling wv.loadUrl() (100% identical to WebActivity!)
            final String siteKey = WebActivity.siteOf(String.valueOf(Uri.parse(site.url).getHost()));
            Warp.whenSettled(() -> {
                if (gen != sessionGen || wv != headless) return;
                boolean useWarp = !Warp.bypassed(siteKey);
                Warp.route(useWarp, () -> {
                    if (gen != sessionGen || wv != headless) return;
                    wv.loadUrl(rt.url);

                    long waitMs = autoFailover
                        ? (rt.needsSearch ? AUTO_SEARCH_TIMEOUT_MS : AUTO_SERVER_TIMEOUT_MS)
                        : (rt.needsSearch ? MANUAL_SEARCH_TIMEOUT_MS : MANUAL_SERVER_TIMEOUT_MS);
                    cancelServerTimeout();
                    serverTimeoutTask = () -> {
                        if (gen != sessionGen || !running || readyResult != null) return;
                        Log.w(TAG, "Server " + curServerNum + " timed out (" + waitMs + "ms)");
                        tryNextServer(gen);
                    };
                    main.postDelayed(serverTimeoutTask, waitMs);
                });
            });
        } catch (Throwable t) {
            Log.e(TAG, "loadInHeadless error", t);
            tryNextServer(gen);
        }
    }

    private static void pressEpisode(final int gen, final WebView v, int season, int ep) {
        if (gen != sessionGen || v != headless) return;
        episodeFound = false;
        v.evaluateJavascript("postMessage({fp:'episode',s:" + season + ",e:" + ep + "},'*')", null);
        main.postDelayed(() -> {
            if (gen != sessionGen || v != headless || episodeFound) return;
            holdForEpisode = false;
            if (sniffer != null && sniffer.has()) onStreamCaptured(gen);
            else kickPlay(gen, v);
        }, 7000);
    }

    private static void runAutoSearch(WebView v, String q, boolean pickOnly) {
        try {
            String yr = baseIntent != null ? String.valueOf(baseIntent.getStringExtra("year")) : "";
            java.util.regex.Matcher y = java.util.regex.Pattern.compile("\\d{4}").matcher(yr);
            v.evaluateJavascript(Sites.readAll(App.app.getAssets().open("autosearch.js"))
                + "(" + JSONObject.quote(q) + "," + JSONObject.quote(y.find() ? y.group() : "") + "," + pickOnly + ")", null);
        } catch (Throwable ignored) { }
    }

    /** Exact same multi-step JS + genuine trusted MotionEvent tap playback trigger as WebActivity.scheduleAutoKickPlay()! */
    private static void kickPlay(final int gen, final WebView v) {
        final String js =
            "(function(){try{"
            + "postMessage({fp:'play'},'*');"
            + "var vids=document.querySelectorAll('video');"
            + "for(var i=0;i<vids.length;i++){try{vids[i].muted=true;vids[i].play().catch(function(){});}catch(e){}}"
            + "var btns=document.querySelectorAll('button,[role=button],.play,.vjs-big-play-button,.plyr__control--overlaid,[class*=play-btn],[aria-label*=Play],[aria-label*=play]');"
            + "for(var j=0;j<btns.length;j++){"
            + "  var r=btns[j].getBoundingClientRect();"
            + "  if(r.width>=24&&r.height>=24&&r.top>=0&&r.top<window.innerHeight){try{btns[j].click();}catch(e){} break;}"
            + "}"
            + "}catch(e){}})()";

        for (long d : new long[]{500, 1400, 3000, 5500, 8500, 12000}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                try {
                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                    v.evaluateJavascript(js, null);
                } catch (Throwable ignored) { }
            }, d);
        }

        // Genuine trusted tap on the full-screen mounted WebView (triggers user-gesture-locked embed players!)
        for (long tapAt : new long[]{2200, 5000, 9000}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                int w = v.getWidth(), h = v.getHeight();
                if (w < 100 || h < 100) return;
                long now = SystemClock.uptimeMillis();
                float cx = w * 0.5f, cy = h * 0.42f;
                MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0);
                MotionEvent up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, cx, cy, 0);
                try {
                    v.dispatchTouchEvent(down);
                    v.dispatchTouchEvent(up);
                } catch (Throwable ignored) { }
                finally {
                    down.recycle();
                    up.recycle();
                }
            }, tapAt);
        }
    }

    private static void pauseHeadlessQuietly() {
        if (headless == null) return;
        try {
            headless.evaluateJavascript("postMessage({fp:'pause',hold:1},'*');document.querySelectorAll('video,audio').forEach(function(m){try{m.pause();m.muted=true;}catch(e){}});", null);
            headless.onPause();
        } catch (Throwable ignored) { }
    }

    private static void onStreamCaptured(final int gen) {
        if (gen != sessionGen || sniffer == null || !running || readyResult != null) return;
        Sniffer.Hit h = sniffer.lastSeen();
        if (h == null || h.url == null || h.url.isEmpty()) return;
        sniffer.handedOff(h);
        cancelServerTimeout();
        cancelHandoffWait();

        Map<String, String> hd = new HashMap<>();
        String ua = headless != null ? headless.getSettings().getUserAgentString() : AdWebHelper.cleanChromeUa(null);
        hd.put("User-Agent", ua);
        String ref = WebActivity.header(h.headers, "Referer");
        String origin = WebActivity.header(h.headers, "Origin");
        if (ref == null) ref = !curPageUrl.isEmpty() ? curPageUrl : (curSite != null ? curSite.url : null);
        if (ref != null) hd.put("Referer", ref);
        if (origin == null && ref != null && !WebActivity.originOf(ref).equals(WebActivity.originOf(h.url))) origin = WebActivity.originOf(ref);
        if (origin != null) hd.put("Origin", origin);

        HotResult res = new HotResult(
            h.url, h.dash, new JSONObject(hd).toString(), new ArrayList<>(sniffer.subtitles()),
            curSite != null ? curSite.name : "HANNUTV",
            curSite != null ? curSite.url : "",
            curPageTitle, curPageUrl, curPoster, curServerNum,
            pServers, pQualities, pAudios
        );

        // Pause the page's player quietly underneath (just like WebActivity!) so in-page sub-servers/quality/Sub-Dub stay 100% clickable!
        pauseHeadlessQuietly();

        // If PlayerActivity is ALREADY waiting on screen, hand over immediately (zero delay)!
        if (readyCallback != null) {
            ReadyCallback cb = readyCallback;
            readyCallback = null;
            running = false;
            emitStatus("Server " + curServerNum + " Ready!", true);
            cb.onStreamReady(res);
            return;
        }

        // Otherwise we are STILL inside the 15-second Ad -> Pre-Buffer ExoPlayer muted for 1 second then PAUSE!
        readyResult = res;
        running = false;
        emitStatus("Buffering Server " + curServerNum + "...", false);
        prewarmExoPlayer(gen, res);
    }

    /** Pre-buffers ExoPlayer silently during the 15s Ad: plays ~1 second muted to warm buffer, then pauses ready for 0.1s instant start! */
    private static void prewarmExoPlayer(final int gen, final HotResult res) {
        if (gen != sessionGen || App.app == null) return;
        try {
            ProxySelector.setDefault(new ProxySelector() {
                @Override public List<Proxy> select(URI uri) {
                    return Collections.singletonList(Warp.proxyFor(uri.getHost()));
                }
                @Override public void connectFailed(URI uri, SocketAddress a, IOException e) { }
            });

            Map<String, String> headers = new HashMap<>();
            String ua = AdWebHelper.cleanChromeUa(null);
            try {
                JSONObject h = new JSONObject(res.headersJson);
                for (java.util.Iterator<String> it = h.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (k.equalsIgnoreCase("User-Agent")) ua = h.getString(k); else headers.put(k, h.getString(k));
                }
            } catch (Exception ignored) { }

            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(ua).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12000).setReadTimeoutMs(25000).setDefaultRequestProperties(headers);
            DataSource.Factory web = new ResolvingDataSource.Factory(http, spec -> {
                String cookie = CookieManager.getInstance().getCookie(spec.uri.toString());
                return cookie == null || cookie.isEmpty() ? spec : spec.withAdditionalHeaders(Collections.singletonMap("Cookie", cookie));
            });
            DataSource.Factory data = new DefaultDataSource.Factory(App.app, web);

            String mime = res.dash ? MimeTypes.APPLICATION_MPD
                : Sniffer.path(res.url).endsWith(".flv") ? MimeTypes.VIDEO_FLV : MimeTypes.APPLICATION_M3U8;
            MediaItem.Builder item = new MediaItem.Builder().setUri(res.url);
            if (!mime.isEmpty()) item.setMimeType(mime);
            List<MediaItem.SubtitleConfiguration> subs = new ArrayList<>();
            for (int i = 0; i < res.subs.size(); i++) {
                String s = res.subs.get(i);
                subs.add(new MediaItem.SubtitleConfiguration.Builder(Uri.parse(s))
                    .setMimeType(Sniffer.path(s).endsWith(".srt") ? MimeTypes.APPLICATION_SUBRIP : MimeTypes.TEXT_VTT)
                    .setLabel(App.t(R.string.player_subs_file, i + 1, PlayerActivity.fileName(s))).build());
            }
            item.setSubtitleConfigurations(subs);

            final SpeechMeter meter = new SpeechMeter();
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(App.app) {
                @Override protected void buildTextRenderers(Context c, androidx.media3.exoplayer.text.TextOutput out, Looper l, int mode,
                                                            ArrayList<androidx.media3.exoplayer.Renderer> list) {
                    int from = list.size();
                    super.buildTextRenderers(c, out, l, mode, list);
                    for (int i = from; i < list.size(); i++) list.set(i, new androidx.media3.exoplayer.ForwardingRenderer(list.get(i)) {
                        @Override public void render(long pos, long elapsed) throws androidx.media3.exoplayer.ExoPlaybackException { super.render(pos - Subs.delayMs * 1000, elapsed); }
                        @Override public void resetPosition(long pos, boolean joining) throws androidx.media3.exoplayer.ExoPlaybackException { super.resetPosition(pos - Subs.delayMs * 1000, joining); }
                    });
                }
                @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(Context c, boolean floatOut, boolean params) {
                    return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(c).setEnableFloatOutput(floatOut).setEnableAudioTrackPlaybackParams(params)
                        .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[]{meter}).build();
                }
            };

            ExoPlayer exo = new ExoPlayer.Builder(App.app, renderers.setEnableDecoderFallback(true).setMediaCodecSelector(PlayerActivity::decoders))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(data))
                .setHandleAudioBecomingNoisy(true)
                .setLoadControl(fastLoadControl())
                .build();

            exo.setSeekParameters(SeekParameters.CLOSEST_SYNC);
            exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setPreferredAudioLanguages(PlayerActivity.audioLanguages())
                .setMaxVideoSize(Integer.MAX_VALUE, PlayerActivity.maxHeight(App.app)).build());
            exo.setVolume(0f);

            long savedPos = History.position(res.siteName, res.pageTitle, res.pageUrl);
            if (PlayerActivity.carryMs > 0 && SystemClock.elapsedRealtime() - PlayerActivity.carryAt < 45000) {
                savedPos = PlayerActivity.carryMs;
                PlayerActivity.carryMs = 0;
            }
            final long startPos = savedPos > 10000 ? savedPos : 0L;

            res.hotPlayer = exo;
            res.hotMediaItem = item;
            res.hotSubList = subs;
            res.hotMeter = meter;
            res.hotResumeMs = startPos;

            exo.addListener(new Player.Listener() {
                boolean warmed;
                @Override public void onPlaybackStateChanged(int s) {
                    if (gen != sessionGen || readyResult != res) return;
                    if (s == Player.STATE_READY && !warmed) {
                        warmed = true;
                        cancelExoStallTimeout();
                        res.playerReady = true;
                        emitStatus("Movie Ready! (Server " + res.serverNumber + ")", true);
                        warmPauseTask = () -> {
                            if (gen != sessionGen || readyResult != res || res.hotPlayer == null) return;
                            try {
                                res.hotPlayer.pause();
                                res.hotPlayer.seekTo(startPos);
                            } catch (Throwable ignored) { }
                        };
                        main.postDelayed(warmPauseTask, 900L);
                    }
                }
                @Override public void onPlayerError(PlaybackException e) {
                    if (gen != sessionGen || readyResult != res) return;
                    Log.w(TAG, "Prewarmed stream error on Server " + res.serverNumber + " -> trying next server!");
                    cancelExoStallTimeout();
                    releaseHotPlayer(res);
                    readyResult = null;
                    running = true;
                    tryNextServer(gen);
                }
            });

            if (startPos > 0) exo.setMediaItem(item.build(), startPos);
            else exo.setMediaItem(item.build());
            exo.prepare();
            exo.play();

            cancelExoStallTimeout();
            exoStallTimeoutTask = () -> {
                if (gen != sessionGen || readyResult != res || res.playerReady) return;
                Log.w(TAG, "Server " + res.serverNumber + " stream stalled > " + EXO_STALL_TIMEOUT_MS + "ms -> switching!");
                releaseHotPlayer(res);
                readyResult = null;
                running = true;
                tryNextServer(gen);
            };
            main.postDelayed(exoStallTimeoutTask, EXO_STALL_TIMEOUT_MS);
        } catch (Throwable t) {
            Log.w(TAG, "prewarmExoPlayer skipped: " + t.getMessage());
            emitStatus("Movie Ready! (Server " + res.serverNumber + ")", true);
        }
    }

    private static void markAllFailed(int gen) {
        if (gen != sessionGen) return;
        destroyHeadless();
        cancelServerTimeout();
        cancelHandoffWait();
        cancelExoStallTimeout();
        running = false;
        failedAll = true;
        emitStatus("Server busy — pick another server", false);
        if (readyCallback != null) {
            ReadyCallback cb = readyCallback;
            readyCallback = null;
            cb.onAllFailed("Change your server");
        }
    }

    private static void emitStatus(String msg, boolean ready) {
        lastStatus = msg;
        StatusListener l = statusListener;
        if (l != null) main.post(() -> l.onStatus(msg, ready));
    }

    private static void cancelHandoffWait() {
        handoffWaiting = false;
        if (handoffTask != null) { main.removeCallbacks(handoffTask); handoffTask = null; }
    }

    private static void cancelExoStallTimeout() {
        if (exoStallTimeoutTask != null) { main.removeCallbacks(exoStallTimeoutTask); exoStallTimeoutTask = null; }
    }

    private static void cancelServerTimeout() {
        if (serverTimeoutTask != null) { main.removeCallbacks(serverTimeoutTask); serverTimeoutTask = null; }
    }

    private static void destroyHeadless() {
        if (headless == null) return;
        WebView wv = headless;
        headless = null;
        try {
            wv.stopLoading();
            wv.removeJavascriptInterface("AnantPlay");
            wv.setWebChromeClient(null);
            wv.setWebViewClient(new WebViewClient());
            if (wv.getParent() instanceof ViewGroup) {
                ((ViewGroup) wv.getParent()).removeView(wv);
            }
            wv.removeAllViews();
            wv.destroy();
        } catch (Throwable ignored) { }
        headlessCtx = null;
    }

    private static void releaseHotPlayer(HotResult r) {
        if (r == null || r.hotPlayer == null) return;
        try { r.hotPlayer.release(); } catch (Throwable ignored) { }
        r.hotPlayer = null;
    }

    static void cancelAll() {
        main.post(() -> cancelAllInternal(true, true));
    }

    private static void cancelAllInternal(boolean releaseReady, boolean clearListeners) {
        sessionGen++;
        cancelServerTimeout();
        cancelHandoffWait();
        cancelExoStallTimeout();
        if (warmPauseTask != null) { main.removeCallbacks(warmPauseTask); warmPauseTask = null; }
        destroyHeadless();
        if (releaseReady && readyResult != null) {
            releaseHotPlayer(readyResult);
            readyResult = null;
        }
        pServers.clear();
        pQualities.clear();
        pAudios.clear();
        running = false;
        failedAll = false;
        lastStatus = "";
        if (clearListeners) {
            readyCallback = null;
            statusListener = null;
            pageMenusListener = null;
        }
    }

    static final class HeadlessBridge {
        final int gen;
        final Sniffer s;
        HeadlessBridge(int gen, Sniffer s) { this.gen = gen; this.s = s; }

        @JavascriptInterface public void stream(String url, boolean dash, String referer, String origin) {
            if (gen != sessionGen) return;
            Map<String, String> h = new HashMap<>();
            if (referer != null && !referer.isEmpty()) h.put("Referer", referer);
            if (origin != null && !origin.isEmpty()) h.put("Origin", origin);
            s.manifest(url, dash, h);
        }

        @JavascriptInterface public void servers(String json, int g) {
            if (gen != sessionGen) return;
            try {
                JSONArray a = new JSONArray(json);
                main.post(() -> {
                    if (gen != sessionGen) return;
                    try {
                        if (g < listsGen) return;
                        if (g > listsGen) { pServers.clear(); pQualities.clear(); listsGen = g; }
                        for (int i = 0; i < a.length(); i++) {
                            if ("a".equals(a.getJSONObject(i).optString("kind"))) { pAudios.clear(); break; }
                        }
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject o = a.getJSONObject(i);
                            String kind = o.optString("kind");
                            ("q".equals(kind) ? pQualities : "a".equals(kind) ? pAudios : pServers)
                                .put(o.getString("k"), new String[]{o.getString("label"), o.optBoolean("on") ? "1" : ""});
                        }
                        Runnable ml = pageMenusListener;
                        if (ml != null) ml.run();
                    } catch (Throwable ignored) { }
                });
            } catch (Throwable ignored) { }
        }

        @JavascriptInterface public void searched() { pendingQuery = null; }
        @JavascriptInterface public void picked() {
            pendingPick = null;
            main.post(() -> {
                if (gen != sessionGen || headless == null) return;
                if (pendingEpAfterLoad != null) {
                    int[] ep = pendingEpAfterLoad;
                    pendingEpAfterLoad = null;
                    main.postDelayed(() -> pressEpisode(gen, headless, ep[0], ep[1]), 3000);
                } else {
                    kickPlay(gen, headless);
                }
            });
        }
        @JavascriptInterface public void episodeFound() {
            episodeFound = true;
            main.post(() -> {
                if (gen != sessionGen || !holdForEpisode) return;
                holdForEpisode = false;
                if (sniffer != null) sniffer.switching();
                if (headless != null) kickPlay(gen, headless);
            });
        }
        @JavascriptInterface public void poster(String src) { if (src != null && src.startsWith("http")) curPoster = src; }
        @JavascriptInterface public void scanDone() {
            main.postDelayed(() -> {
                if (gen != sessionGen) return;
                scanDone = true;
                Runnable ml = pageMenusListener;
                if (ml != null) ml.run();
                if (handoffWaiting && running && !holdForEpisode) {
                    cancelHandoffWait();
                    onStreamCaptured(gen);
                }
            }, 180L);
        }
        @JavascriptInterface public void openNative() { }
        @JavascriptInterface public void videoPlaying() { }
        @JavascriptInterface public boolean cleanVideo() { return true; }
        @JavascriptInterface public boolean pointer() { return false; }
        @JavascriptInterface public void clicked(String href) { }
    }
}
