package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.content.MutableContextWrapper;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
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
 * Unified 100% AnantPlay WebActivity-Parity Server & Sub-Server Engine for HANNUTV:
 * - Pulls Server 1..30, deeplinks, domain-move matching (Sites.same), and @late hooks directly from Sites.java + Sources.java.
 * - Uses PURE AnantPlay frame.js playback triggering (postMessage({fp:'play'},'*') + safe <video>.play() + exact-rect
 *   player-only iframe tap fallback) — NEVER clicks navbar <button> elements!
 * - Full WebActivity WebChromeClient parity (grants EME/DRM permissions, allows same-site window.open, handles JS dialogs).
 * - Full WebActivity WebViewClient parity (allows about:/data:/blob:/javascript: schemes, Cloudflare "Attention Required"
 *   auto-bypass, Cloudflare "Just a moment" wait-extension, and automatic WARP-flip retry on Indian ISP errors).
 * - Keeps the live page WebView paused cleanly after stream capture so Quick Source Streams, Page Quality, & Sub/Dub
 *   all switch seamlessly inside PlayerActivity with ZERO duplicate players!
 */
final class StreamPreloader {
    private static final String TAG = "StreamPreloader";
    private static final long AUTO_SERVER_TIMEOUT_MS = 10000L;
    private static final long AUTO_SEARCH_TIMEOUT_MS = 12500L;
    private static final long MANUAL_SERVER_TIMEOUT_MS = 24000L;
    private static final long MANUAL_SEARCH_TIMEOUT_MS = 26000L;
    private static final long PAGE_CLICK_TIMEOUT_MS = 16000L;
    private static final long EXO_STALL_TIMEOUT_MS = 8500L;
    private static final int MAX_AUTO_SERVERS = 14;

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
        final String ghostServerKey;
        final String ghostServerName;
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
                  int serverNumber, String ghostServerKey, String ghostServerName,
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
            this.ghostServerKey = ghostServerKey == null ? "" : ghostServerKey;
            this.ghostServerName = ghostServerName == null ? "Direct" : ghostServerName;
            this.pageServers = new LinkedHashMap<>(ps);
            this.pageQualities = new LinkedHashMap<>(pq);
            this.pageAudios = new LinkedHashMap<>(pa);
        }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int sessionGen = 0;
    private static int kickGen = 0;

    private static Intent baseIntent;
    private static final class TargetServer {
        final String name, url, ghostKey;
        final int num;
        TargetServer(String name, String url, int num, String ghostKey) {
            this.name = name;
            this.url = url;
            this.num = num;
            this.ghostKey = ghostKey == null ? "" : ghostKey;
        }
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
    private static String audioTriedAt = "", audioNoop = "";
    private static boolean retriedWarpFlip = false;
    private static boolean curUsingWarp = true;
    private static final Map<String, String[]> pServers = new LinkedHashMap<>(), pQualities = new LinkedHashMap<>(), pAudios = new LinkedHashMap<>();
    private static final java.util.Set<String> triedSubKeys = new java.util.HashSet<>();
    private static int scanGen = 0, serversGen = 0, qualitiesGen = 0;
    private static volatile boolean scanDone = false;
    private static volatile boolean handoffWaiting = false;
    private static Runnable handoffTask;
    private static Runnable delayedPauseTask;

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

    /** Keeps active extraction WebView awake if host Activity resumes during server loading. */
    static void onHostResume() {
        if (running && headless != null) {
            try {
                headless.onResume();
                headless.resumeTimers();
            } catch (Throwable ignored) { }
        }
    }

    /** Safely detaches the host when an Activity is destroyed (never leaks Activity window!). */
    static void detachHost(ViewGroup host) {
        if (host == null) return;
        if (headless != null && headless.getParent() == host) {
            try { host.removeView(headless); } catch (Throwable ignored) { }
            if (headlessCtx != null && App.app != null) {
                try { headlessCtx.setBaseContext(new ContextThemeWrapper(App.app, R.style.AppTheme)); } catch (Throwable ignored) { }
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

    /** Returns {key, label} of the next GhostFlix sub-server after the active one (wraps around); null if <= 1 sub-server. */
    static String[] nextSubServer() {
        if (pServers.size() < 2) return null;
        List<String> keys = new ArrayList<>(pServers.keySet());
        int activeIdx = -1;
        for (int i = 0; i < keys.size(); i++) {
            String[] v = pServers.get(keys.get(i));
            if (v != null && !v[1].isEmpty()) { activeIdx = i; break; }
        }
        int nextIdx = (activeIdx + 1) % keys.size();
        String k = keys.get(nextIdx);
        String[] v = pServers.get(k);
        return new String[]{k, v != null ? v[0] : "Server"};
    }

    /** Picks the next untried GhostFlix sub-server for automatic failover during Ad prewarm or stall. */
    private static String[] nextUntriedSubServer() {
        for (Map.Entry<String, String[]> e : pServers.entrySet()) {
            String k = e.getKey();
            String[] v = e.getValue();
            if (v != null && v[1].isEmpty() && !triedSubKeys.contains(k)) {
                return new String[]{k, v[0]};
            }
        }
        return null;
    }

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

    static String activeGhostKey() {
        return curSite != null ? curSite.ghostKey : Sites.GHOST_SERVERS[0].key;
    }

    /** Switches directly to ANY of the 14 GhostFlix servers by its exact URL parameter (&server=nflix, vidup, videasy, vidfast, vidcore, vidrift, vidstuck, vidqueen, vidly, screenscape, cinezo, playapi, flix, or Direct)! */
    static void switchGhostServer(Context ctx, Intent metaIntent, String ghostKey, String ghostName, boolean allowAutoFailover, ReadyCallback cb) {
        if (ctx == null || metaIntent == null) return;
        final String key = ghostKey == null ? "" : ghostKey.trim();
        final String name = (ghostName == null || ghostName.trim().isEmpty()) ? Sites.ghostServerName(key) : ghostName.trim();
        main.post(() -> {
            cancelAllInternal(true, false);
            final int gen = ++sessionGen;
            baseIntent = new Intent(metaIntent);
            baseIntent.removeExtra("url");
            baseIntent.removeExtra("pageUrl");
            baseIntent.putExtra("site", "GhostFlix");
            baseIntent.putExtra("siteUrl", Sites.GHOSTFLIX_URL);
            baseIntent.putExtra("ghostServer", key);
            autoFailover = allowAutoFailover;
            readyCallback = cb;
            running = true;
            failedAll = false;
            readyResult = null;
            queue.clear();
            queueIdx = 0;

            buildGhostQueue(key, allowAutoFailover);
            if (queue.isEmpty()) {
                markAllFailed(gen);
                return;
            }
            emitStatus("Connecting to " + name + "...", false);
            tryNextServer(gen);
        });
    }

    /** Kept for compatibility — routes directly to GhostFlix default server. */
    static void switchServerDirect(Context ctx, Intent metaIntent, Sites.Site targetSite, int serverNum, boolean allowAutoFailover, ReadyCallback cb) {
        String key = metaIntent != null ? metaIntent.getStringExtra("ghostServer") : "";
        if (key == null) key = Sites.GHOST_SERVERS[0].key;
        switchGhostServer(ctx, metaIntent, key, Sites.ghostServerName(key), allowAutoFailover, cb);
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
            kickGen++;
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
                audioNoop = "";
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

            if (!"q".equals(kind) && !"a".equals(kind)) triedSubKeys.add(key);
            cancelDelayedPause();
            emitStatus("Switching to " + (label == null || label.isEmpty() ? "stream" : label) + "...", false);
            mountWebViewToActiveHost(headless);
            headless.onResume();
            headless.resumeTimers();
            sniffer.fresh();
            headless.evaluateJavascript("postMessage({fp:'release'},'*')", null);
            headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(key)
                + ",kind:" + JSONObject.quote(kind == null ? "s" : kind)
                + ",label:" + JSONObject.quote(label == null ? "" : label) + "},'*')", null);

            // CRITICAL: When GhostFlix swaps to a new sub-server iframe inside the SPA, onPageFinished does NOT fire!
            // Schedule kickPlay after 1.6s so the newly mounted server iframe (Prism/Comet/Flux/Dub) ALWAYS starts playing!
            final WebView targetWv = headless;
            final int clickKick = ++kickGen;
            main.postDelayed(() -> {
                if (gen != sessionGen || clickKick != kickGen || targetWv != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                kickPlay(gen, targetWv);
            }, 1600L);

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
        String startKey = in.getStringExtra("ghostServer");
        if (startKey == null) startKey = Sites.GHOST_SERVERS[0].key;
        buildGhostQueue(startKey, autoFailover);
        if (queue.isEmpty()) {
            markAllFailed(gen);
            return;
        }
        emitStatus((initialLoadingMsg ? "Loading " : "Connecting to ") + queue.get(0).name + "...", false);
        tryNextServer(gen);
    }

    /** Builds the pure GhostFlix-only queue across ALL 14 exact GhostFlix servers (ZERO other external sites!). */
    private static void buildGhostQueue(String firstKey, boolean includeFailovers) {
        queue.clear();
        String want = firstKey == null ? "" : firstKey.trim();
        int firstIdx = Sites.ghostServerIndex(want);
        Sites.GhostServer g0 = Sites.GHOST_SERVERS[firstIdx];
        queue.add(new TargetServer(g0.name, Sites.GHOSTFLIX_URL, firstIdx + 1, g0.key));

        if (includeFailovers) {
            for (int i = 0; i < Sites.GHOST_SERVERS.length && queue.size() < MAX_AUTO_SERVERS; i++) {
                if (i == firstIdx) continue;
                Sites.GhostServer gs = Sites.GHOST_SERVERS[i];
                queue.add(new TargetServer(gs.name, Sites.GHOSTFLIX_URL, i + 1, gs.key));
            }
        }
    }

    private static void tryNextServer(final int gen) {
        if (gen != sessionGen) return;
        kickGen++;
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

        cancelDelayedPause();
        pServers.clear();
        pQualities.clear();
        pAudios.clear();
        triedSubKeys.clear();
        scanGen = 0;
        serversGen = 0;
        qualitiesGen = 0;
        scanDone = false;
        curPageUrl = "";
        curPageTitle = "";
        audioTriedAt = "";
        audioNoop = "";
        retriedWarpFlip = false;
        pendingEpAfterLoad = null;
        holdForEpisode = false;
        episodeFound = false;
        curPoster = baseIntent != null ? String.valueOf(baseIntent.getStringExtra("poster")) : "";
        if ("null".equals(curPoster)) curPoster = "";

        Runnable ml = pageMenusListener;
        if (ml != null) main.post(ml);

        emitStatus(queueIdx == 1
            ? ("Connecting to " + curSite.name + "...")
            : ("Auto-switching to " + curSite.name + "..."), false);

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
        out.url = Sites.GHOSTFLIX_URL;
        if (in == null) return out;

        String imdb = String.valueOf(in.getStringExtra("imdb"));
        if ("null".equals(imdb)) imdb = "";
        String tmdb = String.valueOf(in.getStringExtra("tmdb"));
        if ("null".equals(tmdb)) tmdb = "";
        String name = Home.cleanDisplayTitle(in.getStringExtra("name"));
        if (name.isEmpty()) name = Home.cleanDisplayTitle(in.getStringExtra("title"));
        boolean isSeries = in.getBooleanExtra("series", false) || in.getIntExtra("episode", 0) > 0;
        int season = in.getIntExtra("season", 0);
        int ep = in.getIntExtra("episode", 0);

        // Extract TMDB ID from a resumed GhostFlix URL if present (e.g. ghostflix.st/play?id=1153576&type=movie...)
        String origUrl = in.getStringExtra("url");
        if ((tmdb.isEmpty() || !tmdb.matches("\\d+")) && origUrl != null && origUrl.contains("ghostflix") && origUrl.contains("id=")) {
            try {
                Uri ou = Uri.parse(origUrl);
                String qid = ou.getQueryParameter("id");
                if (qid != null && qid.matches("\\d+")) {
                    tmdb = qid;
                    in.putExtra("tmdb", tmdb);
                }
                String qt = ou.getQueryParameter("type");
                if ("tv".equalsIgnoreCase(qt)) isSeries = true;
                String qs = ou.getQueryParameter("season"), qe = ou.getQueryParameter("episode");
                if (qs != null && qs.matches("\\d+") && season <= 0) season = Integer.parseInt(qs);
                if (qe != null && qe.matches("\\d+") && ep <= 0) ep = Integer.parseInt(qe);
            } catch (Throwable ignored) { }
        }

        // Auto-resolve TMDB ID from IMDb ID or title name so GhostFlix URL ALWAYS has the exact numeric TMDB ID!
        if (tmdb.isEmpty() || !tmdb.matches("\\d+")) {
            int tid = HannuTmdb.resolveTmdbId(imdb, "", name, isSeries);
            if (tid > 0) {
                tmdb = String.valueOf(tid);
                in.putExtra("tmdb", tmdb);
            }
        }

        String ghostUrl = Sites.ghostflixPlayUrl(tmdb, isSeries, Math.max(1, season), Math.max(1, ep), site.ghostKey);
        if (ghostUrl != null) {
            out.url = ghostUrl;
        } else {
            out.url = Sites.GHOSTFLIX_URL;
            out.needsSearch = !name.isEmpty();
        }
        Log.i(TAG, "GhostFlix [" + site.name + " | key=" + site.ghostKey + "] -> " + out.url);
        return out;
    }

    private static void scheduleTimeout(final int gen, long ms) {
        cancelServerTimeout();
        serverTimeoutTask = () -> {
            if (gen != sessionGen || !running || readyResult != null) return;
            Log.w(TAG, "Server " + curServerNum + " timed out (" + ms + "ms)");
            tryNextServer(gen);
        };
        main.postDelayed(serverTimeoutTask, ms);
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
                    // Brief 450ms window for frame.js to report in-page quality/audio menus; all 14 GhostFlix servers are already direct URLs!
                    if (scanDone) {
                        onStreamCaptured(gen);
                    } else {
                        cancelHandoffWait();
                        handoffWaiting = true;
                        handoffTask = () -> {
                            handoffWaiting = false;
                            if (gen == sessionGen && running && !holdForEpisode) onStreamCaptured(gen);
                        };
                        main.postDelayed(handoffTask, 450L);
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

            // Create WebView with AppTheme ContextThemeWrapper wrapped in MutableContextWrapper (100% WebActivity parity!)
            Context baseCtx = (activeHost != null && activeHost.getContext() != null)
                ? activeHost.getContext()
                : new ContextThemeWrapper(App.app, R.style.AppTheme);
            headlessCtx = new MutableContextWrapper(baseCtx);
            WebView wv = headless = new WebView(headlessCtx);

            // 100% IDENTICAL WebSettings to AnantPlay's WebActivity!
            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setSupportMultipleWindows(true);
            s.setBuiltInZoomControls(true);
            s.setDisplayZoomControls(false);
            s.setLoadsImagesAutomatically(true);
            s.setBlockNetworkImage(false);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            if (Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(true);
            s.setUserAgentString(AdWebHelper.cleanChromeUa(s.getUserAgentString()));
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(wv, true);

            // Register bridge BEFORE document-start frame.js (exact WebActivity order!)
            wv.addJavascriptInterface(new HeadlessBridge(gen, localSniffer), "AnantPlay");

            try { frameHook = "window.__apLate=" + Sites.lateHosts() + ";" + Sites.readAll(App.app.getAssets().open("frame.js")); }
            catch (IOException ignored) { }
            if (frameHook != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(wv, frameHook, Collections.singleton("*"));
            }

            // 100% AnantPlay WebActivity WebChromeClient parity (EME/DRM permissions, JS dialogs, smart same-site window.open!)
            wv.setWebChromeClient(new WebChromeClient() {
                @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                    cb.invoke(origin, false, false);
                }

                @Override public void onPermissionRequest(PermissionRequest r) {
                    List<String> ok = new ArrayList<>();
                    for (String res : r.getResources()) {
                        if (!res.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                            && !res.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                            ok.add(res);
                        }
                    }
                    if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
                }

                @Override public boolean onJsAlert(WebView v, String url, String message, JsResult r) {
                    r.confirm();
                    return true;
                }

                @Override public boolean onJsConfirm(WebView v, String url, String message, JsResult r) {
                    r.confirm();
                    return true;
                }

                @Override public boolean onJsPrompt(WebView v, String url, String message, String def, JsPromptResult r) {
                    r.cancel();
                    return true;
                }

                @Override public boolean onJsBeforeUnload(WebView v, String url, String message, JsResult r) {
                    r.confirm();
                    return true;
                }

                @Override public Bitmap getDefaultVideoPoster() {
                    return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
                }

                @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                    WebView probe = new WebView(App.app);
                    final boolean[] done = {false};
                    Runnable kill = () -> { try { probe.destroy(); } catch (Throwable ignored) { } };
                    probe.setWebViewClient(new WebViewClient() {
                        void handle(String u) {
                            if (done[0] || u == null || u.startsWith("about:")) return;
                            done[0] = true;
                            main.post(kill);
                            if (gen != sessionGen || !running || headless == null) return;
                            // Open legitimate same-site player windows here; drop 3rd-party ad pop-unders!
                            if (u.matches("(?i)https?://.+")
                                && (WebActivity.sameSite(u, site.url) || WebActivity.sameSite(u, curPageUrl))
                                && !(AdBlock.enabled() && AdBlock.blocked(String.valueOf(Uri.parse(u).getHost())))) {
                                main.post(() -> { if (gen == sessionGen && running && headless != null) headless.loadUrl(u); });
                            }
                        }
                        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { handle(r.getUrl().toString()); return true; }
                        @Override public void onPageStarted(WebView v, String u, Bitmap fav) { handle(u); v.stopLoading(); }
                    });
                    ((WebView.WebViewTransport) resultMsg.obj).setWebView(probe);
                    resultMsg.sendToTarget();
                    main.postDelayed(() -> { if (!done[0]) { done[0] = true; kill.run(); } }, 2500);
                    return true;
                }
            });

            wv.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    String u = r.getUrl().toString();
                    String scheme = String.valueOf(r.getUrl().getScheme()).toLowerCase(Locale.ROOT);
                    // 100% AnantPlay WebActivity parity: allow about:/data:/blob:/javascript: schemes!
                    if (scheme.matches("about|data|blob|javascript")) return false;
                    if (!r.isForMainFrame()) return false;
                    if (scheme.matches("https?")) {
                        return !(r.isRedirect() || WebActivity.sameSite(u, v.getUrl()) || WebActivity.sameSite(u, site.url) || WebActivity.sameSite(u, curPageUrl));
                    }
                    return true;
                }

                @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                    if (gen != sessionGen) return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                    String u = r.getUrl().toString();
                    localSniffer.request(u, r.getRequestHeaders());
                    // ONLY block known 3rd-party AdBlock hosts — NEVER block site assets, redirected site host, CSS, or images!
                    String host = r.getUrl().getHost();
                    if (host == null || r.isForMainFrame() || !AdBlock.enabled() || !AdBlock.blocked(host)
                        || WebActivity.sameSite("https://" + host, site.url)
                        || (!curPageUrl.isEmpty() && WebActivity.sameSite("https://" + host, curPageUrl))) {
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
                        curUsingWarp = false;
                        Warp.route(false, () -> { if (gen == sessionGen && v == headless) v.reload(); });
                        return;
                    }
                    // Cloudflare Turnstile JS verification page -> wait patiently for redirect, do NOT kickPlay early!
                    if (curPageTitle.startsWith("Just a moment")) {
                        emitStatus("Verifying Server " + curServerNum + "...", false);
                        scheduleTimeout(gen, autoFailover ? 12000L : 22000L);
                        return;
                    }
                    String lowT = curPageTitle.toLowerCase(Locale.ROOT);
                    if (autoFailover && (lowT.contains("404 not found") || lowT.contains("403 forbidden") || lowT.contains("access denied"))) {
                        Log.w(TAG, "Server " + curServerNum + " returned " + curPageTitle + " -> switching!");
                        tryNextServer(gen);
                        return;
                    }

                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                    emitStatus("Loading stream on " + site.name + "...", false);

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
                    // Auto-flip WARP route ONCE on Indian ISP / WARP connection errors before failing!
                    if (!retriedWarpFlip && Warp.state == Warp.State.ON) {
                        retriedWarpFlip = true;
                        curUsingWarp = !curUsingWarp;
                        Log.i(TAG, "Server " + curServerNum + " error (" + e.getDescription() + ") -> retrying with WARP=" + curUsingWarp);
                        Warp.route(curUsingWarp, () -> { if (gen == sessionGen && v == headless && running) v.loadUrl(rt.url); });
                        return;
                    }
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
                curUsingWarp = !Warp.bypassed(siteKey);
                Warp.route(curUsingWarp, () -> {
                    if (gen != sessionGen || wv != headless) return;
                    wv.loadUrl(rt.url);

                    long waitMs = autoFailover
                        ? (rt.needsSearch ? AUTO_SEARCH_TIMEOUT_MS : AUTO_SERVER_TIMEOUT_MS)
                        : (rt.needsSearch ? MANUAL_SEARCH_TIMEOUT_MS : MANUAL_SERVER_TIMEOUT_MS);
                    scheduleTimeout(gen, waitMs);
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

    /**
     * Pure AnantPlay-Parity Play Trigger:
     * 1. Sends ONLY `postMessage({fp:'play'},'*')` (handled cleanly by assets/frame.js in ALL frames & cross-origin iframes)
     *    + safe `<video>.play()` — NEVER clicks generic navbar `<button>` elements!
     * 2. Late fallback (only if no stream captured by 4.8s / 10.2s): locates the EXACT bounding rect of the largest visible
     *    `<video>` or `<iframe>` player and dispatches a genuine trusted MotionEvent tap at its exact dead-center!
     */
    private static void kickPlay(final int gen, final WebView v) {
        final int myKick = ++kickGen;
        final String safePlayJs =
            "(function(){try{"
            + "postMessage({fp:'play'},'*');"
            + "var vids=document.querySelectorAll('video');"
            + "for(var i=0;i<vids.length;i++){try{vids[i].muted=true;vids[i].play().catch(function(){});}catch(e){}}"
            + "}catch(e){}})()";

        for (long d : new long[]{800, 2200, 4500, 7500, 11500, 16000}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                try {
                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                    v.evaluateJavascript(safePlayJs, null);
                } catch (Throwable ignored) { }
            }, d);
        }

        // Precision player-only tap fallback (NEVER taps navbar, menus, or random page coordinates!)
        for (long tapAt : new long[]{4800, 10200}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                tapLargestPlayerFrame(gen, myKick, v);
            }, tapAt);
        }
    }

    private static void tapLargestPlayerFrame(final int gen, final int myKick, final WebView v) {
        final String findPlayerJs =
            "(function(){try{"
            + "var best=null,area=0;"
            + "var els=document.querySelectorAll('video,iframe');"
            + "for(var i=0;i<els.length;i++){"
            + "  var r=els[i].getBoundingClientRect();"
            + "  if(r.width>=200&&r.height>=120&&r.bottom>60&&r.top<window.innerHeight){"
            + "    var a=r.width*r.height; if(a>area){area=a; best=r;}"
            + "  }"
            + "}"
            + "if(!best) return '';"
            + "var sx=(best.left+best.width*0.5)/Math.max(1,window.innerWidth);"
            + "var sy=(best.top+best.height*0.5)/Math.max(1,window.innerHeight);"
            + "return sx.toFixed(4)+','+sy.toFixed(4);"
            + "}catch(e){return '';}})()";
        try {
            v.evaluateJavascript(findPlayerJs, res -> {
                if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                if (res == null) return;
                String clean = res.replace("\"", "").trim();
                if (!clean.contains(",")) return;
                try {
                    String[] p = clean.split(",");
                    float sx = Float.parseFloat(p[0]), sy = Float.parseFloat(p[1]);
                    if (sx <= 0.02f || sx >= 0.98f || sy <= 0.05f || sy >= 0.95f) return;
                    int w = v.getWidth(), h = v.getHeight();
                    if (w < 100 || h < 100) return;
                    float cx = w * sx, cy = h * sy;
                    long now = SystemClock.uptimeMillis();
                    MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0);
                    MotionEvent up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, cx, cy, 0);
                    try {
                        v.dispatchTouchEvent(down);
                        v.dispatchTouchEvent(up);
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                } catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }

    /** Exact WebActivity.tryPreferredAudio() parity: auto-picks preferred Hindi/English/Dub audio if offered by the page! */
    private static boolean tryPreferredAudio(final int gen) {
        if (curSite == null || headless == null || pAudios.size() < 2) return false;
        String siteKey = WebActivity.siteOf(String.valueOf(Uri.parse(curSite.url).getHost()));
        String picked = App.prefs.getString("siteAudio:" + siteKey, "");
        if (picked.isEmpty()) {
            for (String[] v : pAudios.values()) {
                if (PlayerActivity.preferredLanguage(v[0])) { picked = v[0]; break; }
            }
        }
        final String want = picked;
        if (want.isEmpty() || curPageUrl.equals(audioTriedAt) || want.equals(audioNoop)) return false;
        audioTriedAt = curPageUrl;
        String wantKey = null, nowKey = null;
        for (Map.Entry<String, String[]> e : pAudios.entrySet()) {
            if (e.getValue()[0].equalsIgnoreCase(want)) wantKey = e.getKey();
            if (!e.getValue()[1].isEmpty()) nowKey = e.getKey();
        }
        if (wantKey == null || wantKey.equals(nowKey)) return false;
        cancelHandoffWait();
        if (sniffer != null) sniffer.switching();
        String[] wantVal = pAudios.get(wantKey);
        headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(wantKey) + ",kind:'a',label:" + JSONObject.quote(wantVal == null ? "" : wantVal[0]) + "},'*')", null);
        final String backKey = nowKey;
        main.postDelayed(() -> {
            if (gen != sessionGen || !running || (sniffer != null && sniffer.has())) return;
            if (backKey != null && headless != null) {
                String[] bv = pAudios.get(backKey);
                headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(backKey) + ",kind:'a',label:" + JSONObject.quote(bv == null ? "" : bv[0]) + "},'*')", null);
            } else {
                audioNoop = want;
            }
            if (sniffer != null) sniffer.unswitch();
        }, 3200L);
        return true;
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
        kickGen++;
        cancelServerTimeout();
        cancelHandoffWait();

        try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }

        Map<String, String> hd = new HashMap<>();
        String ua = headless != null ? headless.getSettings().getUserAgentString() : AdWebHelper.cleanChromeUa(null);
        hd.put("User-Agent", ua);
        String ref = WebActivity.header(h.headers, "Referer");
        String origin = WebActivity.header(h.headers, "Origin");
        if (ref == null) ref = !curPageUrl.isEmpty() ? curPageUrl : (curSite != null ? curSite.url : null);
        if (ref != null) hd.put("Referer", ref);
        if (origin == null && ref != null && !WebActivity.originOf(ref).equals(WebActivity.originOf(h.url))) origin = WebActivity.originOf(ref);
        if (origin != null) hd.put("Origin", origin);

        String gKey = curSite != null ? curSite.ghostKey : "";
        String gName = curSite != null ? curSite.name : "Direct";
        HotResult res = new HotResult(
            h.url, h.dash, new JSONObject(hd).toString(), new ArrayList<>(sniffer.subtitles()),
            "GhostFlix",
            Sites.GHOSTFLIX_URL,
            curPageTitle, curPageUrl, curPoster, curServerNum, gKey, gName,
            pServers, pQualities, pAudios
        );

        for (Map.Entry<String, String[]> e : pServers.entrySet()) {
            if (e.getValue() != null && !e.getValue()[1].isEmpty()) triedSubKeys.add(e.getKey());
        }
        // Keep page's video paused immediately; if GhostFlix server list hasn't finished scanning yet, keep JS awake 1.4s to finish scanning!
        cancelDelayedPause();
        if (headless != null) {
            try {
                headless.evaluateJavascript("postMessage({fp:'pause',hold:1},'*');document.querySelectorAll('video,audio').forEach(function(m){try{m.pause();m.muted=true;}catch(e){}});", null);
            } catch (Throwable ignored) { }
            if (pServers.isEmpty()) {
                scanGen++;
                try { headless.evaluateJavascript("postMessage({fp:'servers',gen:" + scanGen + "},'*')", null); } catch (Throwable ignored) { }
                delayedPauseTask = () -> { if (gen == sessionGen && !running) pauseHeadlessQuietly(); };
                main.postDelayed(delayedPauseTask, 1500L);
            } else {
                pauseHeadlessQuietly();
            }
        }

        // If PlayerActivity is ALREADY waiting on screen, hand over immediately (zero delay)!
        if (readyCallback != null) {
            ReadyCallback cb = readyCallback;
            readyCallback = null;
            running = false;
            emitStatus(gName + " Ready!", true);
            cb.onStreamReady(res);
            return;
        }

        // Otherwise we are STILL inside the 15-second Ad -> Pre-Buffer ExoPlayer muted for 1 second then PAUSE!
        readyResult = res;
        running = false;
        emitStatus("Buffering " + gName + "...", false);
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
                        emitStatus("Movie Ready! (" + res.ghostServerName + ")", true);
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
                    Log.w(TAG, "Prewarmed stream error -> auto-trying next GhostFlix sub-server!");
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
                Log.w(TAG, "Stream stalled > " + EXO_STALL_TIMEOUT_MS + "ms -> auto-trying next GhostFlix sub-server!");
                releaseHotPlayer(res);
                readyResult = null;
                running = true;
                tryNextServer(gen);
            };
            main.postDelayed(exoStallTimeoutTask, EXO_STALL_TIMEOUT_MS);
        } catch (Throwable t) {
            Log.w(TAG, "prewarmExoPlayer skipped: " + t.getMessage());
            emitStatus("Movie Ready! (" + res.ghostServerName + ")", true);
        }
    }

    private static void markAllFailed(int gen) {
        if (gen != sessionGen) return;
        kickGen++;
        destroyHeadless();
        cancelServerTimeout();
        cancelHandoffWait();
        cancelExoStallTimeout();
        cancelDelayedPause();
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

    private static void tryNextSubOrSite(final int gen) {
        if (gen != sessionGen) return;
        String[] nxt = nextUntriedSubServer();
        if (nxt != null && headless != null && sniffer != null) {
            Log.i(TAG, "Auto-switching to GhostFlix sub-server: " + nxt[1]);
            triedSubKeys.add(nxt[0]);
            running = true;
            for (Map.Entry<String, String[]> e : pServers.entrySet()) {
                if (e.getValue() != null) e.getValue()[1] = e.getKey().equals(nxt[0]) ? "1" : "";
            }
            emitStatus("Auto-switching to " + nxt[1] + "...", false);
            cancelDelayedPause();
            mountWebViewToActiveHost(headless);
            headless.onResume();
            headless.resumeTimers();
            sniffer.fresh();
            headless.evaluateJavascript("postMessage({fp:'release'},'*')", null);
            headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(nxt[0])
                + ",kind:'s',label:" + JSONObject.quote(nxt[1]) + "},'*')", null);
            final WebView wv = headless;
            final int myKick = ++kickGen;
            main.postDelayed(() -> {
                if (gen != sessionGen || myKick != kickGen || wv != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                kickPlay(gen, wv);
            }, 1600L);
            scheduleTimeout(gen, 11000L);
            return;
        }
        running = true;
        tryNextServer(gen);
    }

    private static void cancelDelayedPause() {
        if (delayedPauseTask != null) { main.removeCallbacks(delayedPauseTask); delayedPauseTask = null; }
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
        kickGen++;
        cancelServerTimeout();
        cancelHandoffWait();
        cancelExoStallTimeout();
        cancelDelayedPause();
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
                        boolean hasSrv = false, hasQual = false, hasAud = false;
                        for (int i = 0; i < a.length(); i++) {
                            String knd = a.getJSONObject(i).optString("kind");
                            if ("q".equals(knd)) hasQual = true;
                            else if ("a".equals(knd)) hasAud = true;
                            else hasSrv = true;
                        }
                        if (hasSrv && g > serversGen) { pServers.clear(); serversGen = g; }
                        if (hasQual && g > qualitiesGen) { pQualities.clear(); qualitiesGen = g; }
                        if (hasAud) { pAudios.clear(); }
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject o = a.getJSONObject(i);
                            String kind = o.optString("kind");
                            if ("q".equals(kind)) {
                                if (g >= qualitiesGen) pQualities.put(o.getString("k"), new String[]{o.getString("label"), o.optBoolean("on") ? "1" : ""});
                            } else if ("a".equals(kind)) {
                                pAudios.put(o.getString("k"), new String[]{o.getString("label"), o.optBoolean("on") ? "1" : ""});
                            } else {
                                if (g >= serversGen) pServers.put(o.getString("k"), new String[]{o.getString("label"), o.optBoolean("on") ? "1" : ""});
                            }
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
                if (tryPreferredAudio(gen)) return;
                if (handoffWaiting && running && !holdForEpisode) {
                    cancelHandoffWait();
                    onStreamCaptured(gen);
                }
            }, 220L);
        }
        @JavascriptInterface public void openNative() { }
        @JavascriptInterface public void videoPlaying() { }
        @JavascriptInterface public boolean cleanVideo() { return true; }
        @JavascriptInterface public boolean pointer() { return false; }
        @JavascriptInterface public void clicked(String href) { }
    }
}
