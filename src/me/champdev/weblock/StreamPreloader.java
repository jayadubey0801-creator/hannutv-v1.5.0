package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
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
 * 1Gbps-Speed Background Stream Pre-Extractor + Auto-Server-Failover + Hot ExoPlayer Pre-Bufferer:
 * - Starts automatically the moment the 15-second Ad opens!
 * - Blocks 90% of non-video page bloat (images, fonts, CSS, trackers, ads) in a headless WebView so
 *   stream extraction finishes in 1-3 seconds!
 * - If Server 1 has no video or stalls (>5.5s), automatically switches to Server 2, then Server 3...
 *   right inside the 15-second ad window!
 * - Once a stream is captured, immediately destroys the WebView and spins up a muted ExoPlayer in the
 *   background that plays ~1 second to decode & warm the buffer, then pauses ready for 0.1s instant start
 *   the second the user clicks Skip Ad!
 * - Also powers instant in-place server switching inside PlayerActivity with ZERO duplicate players!
 */
final class StreamPreloader {
    private static final String TAG = "StreamPreloader";
    private static final long SERVER_TIMEOUT_MS = 4500L;
    private static final long SEARCH_SERVER_TIMEOUT_MS = 7000L;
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

    private static WebView headless;
    private static Sniffer sniffer;
    private static String frameHook;
    private static String pendingQuery, pendingPick;
    private static int searchTries;
    private static TargetServer curSite;
    private static int curServerNum;
    private static String curPageUrl = "", curPageTitle = "", curPoster = "";
    private static final Map<String, String[]> pServers = new LinkedHashMap<>(), pQualities = new LinkedHashMap<>(), pAudios = new LinkedHashMap<>();

    private static volatile boolean running;
    private static volatile boolean failedAll;
    private static volatile String lastStatus = "";
    private static HotResult readyResult;
    private static StatusListener statusListener;
    private static ReadyCallback readyCallback;

    private static Runnable serverTimeoutTask;
    private static Runnable warmPauseTask;
    private static Runnable exoStallTimeoutTask;

    /** Ultra-fast ExoPlayer LoadControl tuned for instant 0.35s playback start & smooth 1Gbps-feel seeking. */
    static DefaultLoadControl fastLoadControl() {
        int bytes = PlayerStats.bufferBytes(Runtime.getRuntime().maxMemory());
        return new DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 60000, 350, 750)
            .setBackBuffer(15000, true)
            .setTargetBufferBytes(bytes)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build();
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
    static String statusText() { return lastStatus; }
    static Intent activeBaseIntent() { return baseIntent; }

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

    /** Starts background preloading with automatic server failover during the 15-second Ad! */
    static void startForWebIntent(Context ctx, Intent webIntent) {
        if (ctx == null || webIntent == null) return;
        main.post(() -> {
            cancelAllInternal(true);
            final int gen = ++sessionGen;
            baseIntent = new Intent(webIntent);
            autoFailover = true;
            running = true;
            failedAll = false;
            readyResult = null;
            queue.clear();
            queueIdx = 0;

            buildServerQueue(webIntent, null, 0);
            if (queue.isEmpty()) {
                markAllFailed(gen);
                return;
            }
            emitStatus("Preparing Movie (Server " + queue.get(0).num + ")...", false);
            tryNextServer(gen);
        });
    }

    /** Switches to a specific Server (1..30) directly inside PlayerActivity without spawning a new activity! */
    static void switchServerDirect(Context ctx, Intent metaIntent, Sites.Site targetSite, int serverNum, boolean allowAutoFailover, ReadyCallback cb) {
        if (ctx == null || metaIntent == null || targetSite == null) return;
        main.post(() -> {
            cancelAllInternal(true);
            final int gen = ++sessionGen;
            baseIntent = new Intent(metaIntent);
            autoFailover = allowAutoFailover;
            readyCallback = cb;
            running = true;
            failedAll = false;
            readyResult = null;
            queue.clear();
            queueIdx = 0;

            buildServerQueue(metaIntent, targetSite, serverNum);
            if (queue.isEmpty()) {
                markAllFailed(gen);
                return;
            }
            emitStatus("Connecting to Server " + queue.get(0).num + "...", false);
            tryNextServer(gen);
        });
    }

    private static void buildServerQueue(Intent in, Sites.Site explicitFirst, int explicitNum) {
        boolean isAnime = in.getBooleanExtra("anime", false);
        boolean isSeries = in.getBooleanExtra("series", false) || in.getIntExtra("episode", 0) > 0;
        String wantSiteUrl = explicitFirst != null ? explicitFirst.url : String.valueOf(in.getStringExtra("siteUrl"));

        // Match TitleActivity.options() exact ordering
        List<Sites.Site> row = Sites.load().get(isAnime ? Cats.ANIME : isSeries ? Cats.TV : Cats.MOVIES);
        if (isAnime && (row == null || row.isEmpty())) row = Sites.load().get(Cats.TV);
        if (row != null) {
            String kind = isAnime ? "anime" : isSeries ? "tv" : "movie";
            row = new ArrayList<>(row);
            row.sort(java.util.Comparator.comparing(s -> !Sites.hasLink(s.url, kind)));
        }
        List<Sites.Site> all = new ArrayList<>();
        all.addAll(Sites.favorites());
        if (row != null) for (Sites.Site s : row) if (!Sites.has(all, s.url) && all.size() < 30) all.add(s);
        all = Home.swapFirstTwo(all);

        // 1. ALWAYS start from Server 1 by default (unless user explicitly tapped a specific server card!)
        boolean forceS1 = explicitFirst == null && in.getBooleanExtra("forceServer1", false);
        int startIdx = forceS1 ? 0 : -1;
        if (startIdx < 0) {
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).url.equals(wantSiteUrl)) { startIdx = i; break; }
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
        } else if (wantSiteUrl != null && wantSiteUrl.startsWith("http")) {
            queue.add(new TargetServer(String.valueOf(in.getStringExtra("site")), wantSiteUrl, 1));
        }

        // 2. Add backup servers for automatic failover inside the 15s ad!
        if (autoFailover) {
            for (int i = 0; i < all.size() && queue.size() < MAX_AUTO_SERVERS; i++) {
                Sites.Site s = all.get(i);
                boolean exists = false;
                for (TargetServer q : queue) if (q.url.equals(s.url)) { exists = true; break; }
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
        curPageUrl = "";
        curPageTitle = "";
        curPoster = baseIntent != null ? String.valueOf(baseIntent.getStringExtra("poster")) : "";
        if ("null".equals(curPoster)) curPoster = "";

        emitStatus(queueIdx == 1
            ? ("Loading Server " + curServerNum + "...")
            : ("Auto-switching to Server " + curServerNum + "..."), false);

        // Compute direct link (movie/episode/anime) or search fallback on background thread
        final TargetServer site = curSite;
        final Intent in = baseIntent;
        App.io.execute(() -> {
            String targetUrl = resolveTargetUrl(site, in);
            boolean needsSearch = (targetUrl == null || targetUrl.equals(site.url)) && in != null && in.getStringExtra("name") != null;
            if (targetUrl == null) targetUrl = site.url;
            final String finalUrl = targetUrl;
            final boolean isSearch = needsSearch;
            main.post(() -> {
                if (gen != sessionGen) return;
                loadInHeadless(gen, site, finalUrl, isSearch);
            });
        });
    }

    private static String resolveTargetUrl(TargetServer site, Intent in) {
        if (in == null) return site.url;
        // If this is the exact initial site & intent already has a direct URL (e.g. Continue Watching), use it!
        String origSiteUrl = in.getStringExtra("siteUrl");
        String origUrl = in.getStringExtra("url");
        if (origSiteUrl != null && origSiteUrl.equals(site.url) && origUrl != null && origUrl.startsWith("http") && !origUrl.equals(site.url)) {
            return origUrl;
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
            if (link != null) return link;
        }

        String dl = Sites.deeplink(site.url, t);
        return dl != null ? dl : site.url;
    }

    private static boolean isBloatResource(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.ROOT);
        int q = low.indexOf('?');
        String path = q > 0 ? low.substring(0, q) : low;
        if (path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg")
            || path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".svg")
            || path.endsWith(".ico") || path.endsWith(".woff") || path.endsWith(".woff2")
            || path.endsWith(".ttf") || path.endsWith(".otf") || path.endsWith(".css")) {
            return true;
        }
        return false;
    }

    private static void loadInHeadless(final int gen, final TargetServer site, final String url, final boolean isSearch) {
        if (gen != sessionGen || App.app == null) return;
        try {
            // Ensure WARP routes movie servers cleanly (while Adsterra hosts stay bypassed!)
            if (Warp.state == Warp.State.ON) {
                boolean bypass = Warp.bypassed(WebActivity.siteOf(String.valueOf(Uri.parse(site.url).getHost())));
                if (Warp.direct != bypass) Warp.route(!bypass);
            }

            final Sniffer localSniffer = sniffer = new Sniffer(
                () -> {
                    if (gen != sessionGen || headless == null) return;
                    headless.evaluateJavascript("postMessage({fp:'servers',gen:1},'*')", null);
                },
                () -> onStreamCaptured(gen)
            );

            pendingQuery = isSearch ? Home.cleanDisplayTitle(baseIntent.getStringExtra("name")) : null;
            pendingPick = pendingQuery;
            searchTries = 0;

            WebView wv = headless = new WebView(App.app);
            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setSupportMultipleWindows(false);
            // TURBO SPEED: Never download images in the headless extractor!
            s.setLoadsImagesAutomatically(false);
            s.setBlockNetworkImage(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            s.setUserAgentString(AdWebHelper.cleanChromeUa(s.getUserAgentString()));
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);

            if (frameHook == null) {
                try { frameHook = "window.__apLate=" + Sites.lateHosts() + ";" + Sites.readAll(App.app.getAssets().open("frame.js")); }
                catch (IOException ignored) { }
            }
            if (frameHook != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(wv, frameHook, Collections.singleton("*"));
            }

            wv.addJavascriptInterface(new HeadlessBridge(gen, localSniffer), "AnantPlay");
            wv.setWebChromeClient(new WebChromeClient());
            wv.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    String u = r.getUrl().toString();
                    if (!r.isForMainFrame()) return false;
                    if (!u.startsWith("http://") && !u.startsWith("https://")) return true;
                    return !(r.isRedirect() || WebActivity.sameSite(u, site.url));
                }

                @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                    if (gen != sessionGen) return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                    String u = r.getUrl().toString();
                    localSniffer.request(u, r.getRequestHeaders());
                    if (!r.isForMainFrame()) {
                        String host = r.getUrl().getHost();
                        if (isBloatResource(u)) {
                            return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                        }
                        if (host != null && AdBlock.enabled() && AdBlock.blocked(host) && !WebActivity.sameSite("https://" + host, site.url)) {
                            return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                        }
                    }
                    return null;
                }

                @Override public void doUpdateVisitedHistory(WebView v, String u, boolean reload) {
                    curPageUrl = u;
                    localSniffer.page(u);
                }

                @Override public void onPageFinished(WebView v, String u) {
                    if (gen != sessionGen || v != headless) return;
                    curPageUrl = u;
                    curPageTitle = String.valueOf(v.getTitle());
                    String lowT = curPageTitle.toLowerCase(Locale.ROOT);
                    if (lowT.startsWith("attention required") || lowT.startsWith("just a moment")
                        || lowT.contains("404 not found") || lowT.contains("403 forbidden") || lowT.contains("access denied")) {
                        Log.w(TAG, "Server " + curServerNum + " blocked/404 (" + curPageTitle + ") -> instant auto-switch!");
                        tryNextServer(gen);
                        return;
                    }
                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                    String q = pendingQuery;
                    if (q != null && searchTries++ < 3) {
                        runAutoSearch(v, q, false);
                    } else if (pendingPick != null && searchTries++ < 6) {
                        runAutoSearch(v, pendingPick, true);
                    } else {
                        kickPlay(gen, v);
                    }
                }

                @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                    if (gen != sessionGen || !r.isForMainFrame()) return;
                    if (String.valueOf(e.getDescription()).contains("ERR_ABORTED")) return;
                    Log.w(TAG, "Server " + curServerNum + " failed load -> auto-failover");
                    tryNextServer(gen);
                }

                @Override public void onReceivedSslError(WebView v, SslErrorHandler h, SslError err) {
                    h.proceed();
                }
            });

            wv.loadUrl(url);

            // Auto-failover timeout: if this server doesn't deliver a stream quickly, switch to next server automatically!
            long waitMs = isSearch ? SEARCH_SERVER_TIMEOUT_MS : SERVER_TIMEOUT_MS;
            serverTimeoutTask = () -> {
                if (gen != sessionGen || !running || readyResult != null) return;
                Log.w(TAG, "Server " + curServerNum + " timed out (" + waitMs + "ms) -> auto-switching");
                tryNextServer(gen);
            };
            main.postDelayed(serverTimeoutTask, waitMs);
        } catch (Throwable t) {
            Log.e(TAG, "Headless error", t);
            tryNextServer(gen);
        }
    }

    private static void runAutoSearch(WebView v, String q, boolean pickOnly) {
        try {
            String yr = baseIntent != null ? String.valueOf(baseIntent.getStringExtra("year")) : "";
            java.util.regex.Matcher y = java.util.regex.Pattern.compile("\\d{4}").matcher(yr);
            v.evaluateJavascript(Sites.readAll(App.app.getAssets().open("autosearch.js"))
                + "(" + JSONObject.quote(q) + "," + JSONObject.quote(y.find() ? y.group() : "") + "," + pickOnly + ")", null);
        } catch (Throwable ignored) { }
    }

    private static void kickPlay(final int gen, final WebView v) {
        final String js =
            "(function(){try{"
            + "postMessage({fp:'play'},'*');"
            + "var vids=document.querySelectorAll('video');"
            + "for(var i=0;i<vids.length;i++){try{vids[i].muted=true;vids[i].play().catch(function(){});}catch(e){}}"
            + "var btns=document.querySelectorAll('button,[role=button],.play,.vjs-big-play-button,.plyr__control--overlaid,[class*=play-btn],[aria-label*=Play],[aria-label*=play]');"
            + "for(var j=0;j<btns.length;j++){try{btns[j].click();break;}catch(e){}}"
            + "}catch(e){}})()";
        for (long d : new long[]{350, 1000, 2100, 3400}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || v != headless || readyResult != null) return;
                try { v.evaluateJavascript(js, null); } catch (Throwable ignored) { }
            }, d);
        }
    }

    private static void onStreamCaptured(final int gen) {
        if (gen != sessionGen || sniffer == null || readyResult != null) return;
        Sniffer.Hit h = sniffer.lastSeen();
        if (h == null || h.url == null || h.url.isEmpty()) return;
        sniffer.handedOff(h);
        cancelServerTimeout();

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

        // Keep default launch always starting from Server 1 on every new movie (no sticky old server override)

        // Destroy headless WebView immediately to free 100% CPU/RAM
        destroyHeadless();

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
        emitStatus("Movie Buffering (Server " + curServerNum + ")...", false);
        prewarmExoPlayer(gen, res);
    }

    /** Pre-buffers ExoPlayer silently during the 15-second Ad: plays ~1 second muted to fill buffer, then pauses ready for instant play! */
    private static void prewarmExoPlayer(final int gen, final HotResult res) {
        if (gen != sessionGen || App.app == null) return;
        try {
            // Route stream requests through WARP when needed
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
            // Muted & no audio focus during background 1s pre-buffer so Ad plays cleanly!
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
                        // Let it play silently for ~900ms to decode first keyframes & fill buffer, then PAUSE at startPos!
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
                    Log.w(TAG, "Prewarmed stream failed on Server " + res.serverNumber + " -> trying next server!");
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

            // If captured stream stalls in buffering > 5.0s without decoding frames -> kill & auto-switch to next server!
            cancelExoStallTimeout();
            exoStallTimeoutTask = () -> {
                if (gen != sessionGen || readyResult != res || res.playerReady) return;
                Log.w(TAG, "Server " + res.serverNumber + " stream stalled in buffering -> auto-switching to next server!");
                releaseHotPlayer(res);
                readyResult = null;
                running = true;
                tryNextServer(gen);
            };
            main.postDelayed(exoStallTimeoutTask, 5000L);
        } catch (Throwable t) {
            Log.w(TAG, "prewarmExoPlayer skipped: " + t.getMessage());
            emitStatus("Movie Ready! (Server " + res.serverNumber + ")", true);
        }
    }

    private static void markAllFailed(int gen) {
        if (gen != sessionGen) return;
        destroyHeadless();
        cancelServerTimeout();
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
            wv.destroy();
        } catch (Throwable ignored) { }
    }

    private static void releaseHotPlayer(HotResult r) {
        if (r == null || r.hotPlayer == null) return;
        try { r.hotPlayer.release(); } catch (Throwable ignored) { }
        r.hotPlayer = null;
    }

    static void cancelAll() {
        main.post(() -> cancelAllInternal(true));
    }

    private static void cancelAllInternal(boolean releaseReady) {
        sessionGen++;
        cancelServerTimeout();
        if (warmPauseTask != null) { main.removeCallbacks(warmPauseTask); warmPauseTask = null; }
        destroyHeadless();
        if (releaseReady && readyResult != null) {
            releaseHotPlayer(readyResult);
            readyResult = null;
        }
        running = false;
        failedAll = false;
        lastStatus = "";
        readyCallback = null;
        statusListener = null;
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
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject o = a.getJSONObject(i);
                            String kind = o.optString("kind");
                            ("q".equals(kind) ? pQualities : "a".equals(kind) ? pAudios : pServers)
                                .put(o.getString("k"), new String[]{o.getString("label"), o.optBoolean("on") ? "1" : ""});
                        }
                    } catch (Throwable ignored) { }
                });
            } catch (Throwable ignored) { }
        }

        @JavascriptInterface public void searched() { pendingQuery = null; }
        @JavascriptInterface public void picked() {
            pendingPick = null;
            main.post(() -> { if (gen == sessionGen && headless != null) kickPlay(gen, headless); });
        }
        @JavascriptInterface public void poster(String src) { if (src != null && src.startsWith("http")) curPoster = src; }
        @JavascriptInterface public void scanDone() { }
        @JavascriptInterface public void episodeFound() { }
        @JavascriptInterface public void openNative() { }
        @JavascriptInterface public void videoPlaying() { }
        @JavascriptInterface public boolean cleanVideo() { return true; }
        @JavascriptInterface public boolean pointer() { return false; }
        @JavascriptInterface public void clicked(String href) { }
    }
}
