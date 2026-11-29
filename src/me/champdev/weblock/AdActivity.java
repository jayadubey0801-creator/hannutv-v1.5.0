package me.champdev.weblock;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.MutableContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * High-Speed Adsterra Full-Screen Skippable Ad Activity (Mobile & Android TV):
 * - Mobile: background WebView preloading so ads open in <1 second.
 * - Android TV: DNS pre-warming + fresh Activity-context WebView (NEVER reparents offscreen
 *   Application-context WebView, completely eliminating Android TV's black GPU texture bug!).
 * - Minimum 15-second countdown starts ONLY after real visible ad content renders on screen.
 * - Android TV failsafe: if no ad renders within 10s on TV, Skip Ad unlocks with D-pad focus.
 * - 100% English UI everywhere (including Private DNS / AdBlocker warning screen).
 */
public class AdActivity extends Activity {
    private static final String TAG = "HannuAds";
    private static final int AD_DURATION_SEC = 15;
    private static final long PRELOAD_MAX_AGE_MS = 180000L;

    // <-- Paste your Active Smartlink_1 and Smartlink_2 URLs here (from Adsterra COPY LINK) -->
    static final String[] SMARTLINKS = {
        "https://asiafilm.org/4/cd38115c48f65acb2f111de1cdc402e5",
        "https://asiafilm.org/4/4d454525b12b624de4c11ab30df727f9"
    };

    private static int nextLinkIdx = 0;

    // ---- Background Preloader (Mobile WebView preload; TV DNS-only prewarm) ----
    private static final Handler globalUi = new Handler(Looper.getMainLooper());
    private static MutableContextWrapper preloadedCtx;
    private static WebView preloadedWeb;
    private static boolean preloadReady;
    private static boolean preloadLoading;
    private static long preloadedAt;
    private static int preloadTryIdx;

    private static List<String> validSmartlinks() {
        List<String> remote = HannuConfig.smartlinks();
        if (!remote.isEmpty()) return remote;
        List<String> out = new ArrayList<>();
        for (String u : SMARTLINKS) {
            if (u != null && u.trim().startsWith("http")) out.add(u.trim());
        }
        return out;
    }

    public static void init(Context ctx) {
        if (ctx != null) globalUi.postDelayed(() -> preload(ctx), 1500);
    }

    public static void preload(Context ctx) {
        if (ctx == null || App.app == null) return;
        List<String> wl = validSmartlinks();
        AdWebHelper.prewarmDns(wl.toArray(new String[0]));
        // CRITICAL: Never reparent an offscreen MutableContextWrapper WebView on Android TV
        // (Mali/Amlogic TV GPUs paint reparented Application-context WebViews solid black!)
        if (App.tv) return;

        globalUi.post(() -> {
            if (WebActivity.active != null) return;
            if (DnsGuard.hasKnownPrivateDns(App.app)) return;
            List<String> links = validSmartlinks();
            if (links.isEmpty()) return;

            long age = SystemClock.elapsedRealtime() - preloadedAt;
            if (preloadedWeb != null && (preloadReady || preloadLoading) && age < PRELOAD_MAX_AGE_MS) {
                return;
            }
            discardPreload();

            preloadLoading = true;
            preloadReady = false;
            preloadedAt = SystemClock.elapsedRealtime();
            final int startOffset = Math.abs(nextLinkIdx++) % links.size();
            preloadTryIdx = 0;

            try {
                MutableContextWrapper mc = new MutableContextWrapper(App.app);
                WebView wv = new WebView(mc);
                wv.setBackgroundColor(Color.WHITE);
                AdWebHelper.configureChromeLike(wv, true);
                preloadedCtx = mc;
                preloadedWeb = wv;

                wv.setWebChromeClient(new WebChromeClient());
                wv.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                        String u = r.getUrl().toString();
                        return !(u.startsWith("http://") || u.startsWith("https://"));
                    }
                    @Override public void onPageStarted(WebView v, String url, Bitmap favicon) {
                        AdWebHelper.injectShimFallback(v);
                    }
                    @Override public void onPageFinished(WebView v, String url) {
                        if (v != preloadedWeb || preloadReady) return;
                        if (url == null || !url.startsWith("http")) return;
                        globalUi.postDelayed(() -> {
                            if (v != preloadedWeb || preloadReady) return;
                            v.evaluateJavascript(
                                "(function(){"
                                + "var txt=((document.body&&document.body.innerText)||'').trim();"
                                + "var low=txt.toLowerCase();"
                                + "if(low.indexOf('information center')>=0 && low.indexOf('about this resource')>=0) return 'SAFE';"
                                + "var media=document.querySelectorAll('img,video,iframe,canvas,svg,button,a').length;"
                                + "if(txt.length>20 || media>=1) return 'OK';"
                                + "return 'WAIT';})()",
                                res -> {
                                    if (v != preloadedWeb) return;
                                    if ("\"OK\"".equals(res)) {
                                        preloadReady = true;
                                        preloadLoading = false;
                                    } else if ("\"SAFE\"".equals(res)) {
                                        preloadTryIdx++;
                                        if (preloadTryIdx < links.size()) {
                                            v.loadUrl(links.get((startOffset + preloadTryIdx) % links.size()), AdWebHelper.refererHeaders());
                                        } else {
                                            preloadLoading = false;
                                        }
                                    }
                                });
                        }, 600);
                    }
                    @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                        if (v != preloadedWeb || !r.isForMainFrame()) return;
                        preloadTryIdx++;
                        if (preloadTryIdx < links.size()) {
                            v.loadUrl(links.get((startOffset + preloadTryIdx) % links.size()), AdWebHelper.refererHeaders());
                        } else {
                            preloadLoading = false;
                        }
                    }
                });

                AdWebHelper.runDirectFast(() -> {
                    if (preloadedWeb != wv) return;
                    try {
                        wv.onResume();
                        wv.resumeTimers();
                        wv.loadUrl(links.get(startOffset), AdWebHelper.refererHeaders());
                    } catch (Throwable ignored) {
                        preloadLoading = false;
                    }
                });
            } catch (Throwable t) {
                Log.w(TAG, "Preload failed", t);
                discardPreload();
            }
        });
    }

    private static void discardPreload() {
        preloadReady = false;
        preloadLoading = false;
        if (preloadedWeb != null) {
            try {
                preloadedWeb.stopLoading();
                preloadedWeb.setWebViewClient(new WebViewClient());
                preloadedWeb.setWebChromeClient(null);
                preloadedWeb.destroy();
            } catch (Throwable ignored) { }
            preloadedWeb = null;
        }
        preloadedCtx = null;
    }

    public static void launch(Activity from, Intent nextIntent) {
        if (from == null || nextIntent == null) return;
        if (!HannuConfig.adsEnabled()) {
            try { from.startActivity(nextIntent); } catch (Throwable ignored) { }
            return;
        }
        try {
            Intent i = new Intent(from, AdActivity.class);
            i.putExtra("next", nextIntent);
            from.startActivity(i);
        } catch (Throwable t) {
            Log.e(TAG, "AdActivity launch failed", t);
            try { from.startActivity(nextIntent); } catch (Throwable ignored) { }
        }
    }

    // ---- Instance state ----
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root, preloaderHost;
    private WebView adWeb;
    private LinearLayout loadingOverlay, sponsorBox, failBtns;
    private View loadSpinner;
    private TextView statusText, skipBtn, preloadBadge;
    private boolean preloadingStarted;
    private View blockOverlay;

    private final List<String> activeLinks = new ArrayList<>();
    private int currentTry = 0;
    private int timeLeft = HannuConfig.adDurationSec();
    private boolean canSkip, countdownStarted, adLoaded, navigated, adblockDetected, adStarted, adFailed;
    private boolean tickerPaused, usingPreloaded, preloadedWasReady;

    private Runnable pendingVerify;
    private Runnable pendingAttemptTimeout;
    private Runnable pendingBannerTimeout;
    private Runnable tvFailsafeSkip;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xFF0A090E);
        getWindow().setNavigationBarColor(0xFF0A090E);
        try {
            collectLinks();
            buildUi();

            if (DnsGuard.hasKnownPrivateDns(this)) {
                showDnsBlocked();
                return;
            }
            DnsGuard.check(this, blocked -> {
                if (isFinishing() || navigated) return;
                if (blocked) showDnsBlocked();
            });

            if (App.tv) {
                tvFailsafeSkip = () -> {
                    if (!adLoaded && !countdownStarted && !adblockDetected && !isFinishing() && !navigated) {
                        Log.i(TAG, "TV 10s no-ad failsafe triggered: unlocking Skip button");
                        cancelPendingTimeouts();
                        if (loadSpinner != null) loadSpinner.setVisibility(View.GONE);
                        statusText.setText("HANNUTV Sponsored");
                        unlockSkipButton();
                    }
                };
                ui.postDelayed(tvFailsafeSkip, HannuConfig.tvNoAdSkipMs());
            }

            AdWebHelper.runDirectFast(this::startAdOnce);
            Intent nextCheck = getIntent().getParcelableExtra("next");
            if (StreamPreloader.isStealthWebIntent(nextCheck)) {
                preloadingStarted = true;
                StreamPreloader.setStatusListener((msg, ready) -> {
                    if (preloadBadge == null || isFinishing()) return;
                    preloadBadge.setVisibility(View.VISIBLE);
                    preloadBadge.setText((ready ? "✓  " : "⚡  ") + msg);
                    preloadBadge.setTextColor(ready ? Home.GREEN : Home.TEXT);
                    preloadBadge.setBackground(Home.rounded(ready ? 0xDD113322 : 0xDD1A1721, Home.dp(this, 18)));
                });
                StreamPreloader.attachHost(preloaderHost);
                ui.postDelayed(() -> {
                    if (!isFinishing() && !navigated && !adblockDetected) {
                        StreamPreloader.attachHost(preloaderHost);
                        StreamPreloader.startForWebIntent(this, nextCheck);
                    }
                }, 450L);
            }
        } catch (Throwable t) {
            Log.e(TAG, "AdActivity onCreate error", t);
            goNext();
        }
    }

    private void collectLinks() {
        activeLinks.clear();
        List<String> valid = validSmartlinks();
        if (valid.isEmpty()) return;
        int start = Math.abs(nextLinkIdx++) % valid.size();
        for (int i = 0; i < valid.size(); i++) {
            activeLinks.add(valid.get((start + i) % valid.size()));
        }
    }

    private void attachAdWebClient(WebView wv) {
        wv.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                WebView probe = new WebView(AdActivity.this);
                probe.setWebViewClient(new WebViewClient() {
                    boolean handled;
                    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                        route(r.getUrl().toString(), isUserGesture);
                        return true;
                    }
                    @Override public void onPageStarted(WebView v, String url, Bitmap fav) {
                        route(url, isUserGesture);
                        v.stopLoading();
                    }
                    void route(String url, boolean userTap) {
                        if (handled || url == null || !url.startsWith("http")) return;
                        handled = true;
                        App.main.post(() -> {
                            try { probe.destroy(); } catch (Throwable ignored) { }
                            if (isFinishing()) return;
                            if (userTap && adLoaded) {
                                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
                            } else if (adWeb != null) {
                                adWeb.loadUrl(url, AdWebHelper.refererHeaders());
                            }
                        });
                    }
                });
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(probe);
                resultMsg.sendToTarget();
                return true;
            }
        });

        wv.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    if (r.hasGesture() && adLoaded) {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); } catch (Exception ignored) { }
                        return true;
                    }
                    return false;
                }
                return true;
            }

            @Override public void onPageStarted(WebView v, String url, Bitmap favicon) {
                AdWebHelper.injectShimFallback(v);
                cancelPendingVerify();
            }

            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                if (App.tv) handler.proceed();
                else super.onReceivedSslError(view, handler, error);
            }

            @Override public void onPageFinished(WebView v, String url) {
                if (isFinishing() || adblockDetected || adLoaded) return;
                if (url == null || !url.startsWith("http")) return;
                scheduleVerifyAd(v, 0);
            }

            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame() && !adLoaded) {
                    tryNextOrFallback();
                }
            }
        });
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A090E);

        // Adopt preloaded WebView ONLY on Mobile; on TV ALWAYS create fresh Activity-context WebView!
        long age = SystemClock.elapsedRealtime() - preloadedAt;
        if (!App.tv && preloadedWeb != null && preloadedCtx != null && age < PRELOAD_MAX_AGE_MS) {
            adWeb = preloadedWeb;
            preloadedCtx.setBaseContext(this);
            usingPreloaded = true;
            preloadedWasReady = preloadReady;
            preloadedWeb = null;
            preloadedCtx = null;
            preloadReady = false;
            preloadLoading = false;
            ViewGroup oldParent = (ViewGroup) adWeb.getParent();
            if (oldParent != null) oldParent.removeView(adWeb);
        } else {
            discardPreload();
            adWeb = new WebView(this);
            adWeb.setBackgroundColor(Color.WHITE);
            AdWebHelper.configureChromeLike(adWeb, true);
        }

        adWeb.setVisibility(View.VISIBLE);
        if (App.tv) {
            adWeb.setFocusable(false);
            adWeb.setFocusableInTouchMode(false);
        }
        // Full-screen background host at index 0 (behind opaque adWeb & loadingOverlay) for 100% live preloading!
        preloaderHost = StreamPreloader.createHostContainer(this);
        root.addView(preloaderHost, new FrameLayout.LayoutParams(-1, -1));

        attachAdWebClient(adWeb);
        root.addView(adWeb, new FrameLayout.LayoutParams(-1, -1));

        // Dark loading overlay (covers adWeb until real visible ad content renders)
        loadingOverlay = new LinearLayout(this);
        loadingOverlay.setOrientation(LinearLayout.VERTICAL);
        loadingOverlay.setGravity(Gravity.CENTER);
        loadingOverlay.setBackgroundColor(0xFF0A090E);
        loadingOverlay.setPadding(Home.dp(this, 24), 0, Home.dp(this, 24), 0);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Home.dp(this, 80), Home.dp(this, 80));
        lp.bottomMargin = Home.dp(this, 18);
        loadingOverlay.addView(logo, lp);

        loadSpinner = new Home.Spinner(this);
        loadingOverlay.addView(loadSpinner, new LinearLayout.LayoutParams(Home.dp(this, 42), Home.dp(this, 42)));

        statusText = new TextView(this);
        statusText.setText("Connecting HANNUTV Sponsored...");
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(17);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(-1, -2);
        stp.topMargin = Home.dp(this, 16);
        loadingOverlay.addView(statusText, stp);

        sponsorBox = new LinearLayout(this);
        sponsorBox.setOrientation(LinearLayout.VERTICAL);
        sponsorBox.setGravity(Gravity.CENTER_HORIZONTAL);
        sponsorBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-1, -2);
        sbp.topMargin = Home.dp(this, 22);
        loadingOverlay.addView(sponsorBox, sbp);

        // Retry / Back buttons (Mobile offline fallback only; TV uses 10s auto-skip)
        failBtns = new LinearLayout(this);
        failBtns.setGravity(Gravity.CENTER);
        failBtns.setVisibility(View.GONE);
        LinearLayout.LayoutParams fbp = new LinearLayout.LayoutParams(-2, -2);
        fbp.topMargin = Home.dp(this, 20);

        TextView retryAdBtn = new TextView(this);
        retryAdBtn.setText("Retry Ad");
        retryAdBtn.setTextColor(Color.WHITE);
        retryAdBtn.setTextSize(15);
        retryAdBtn.setTypeface(null, Typeface.BOLD);
        retryAdBtn.setPadding(Home.dp(this, 24), Home.dp(this, 11), Home.dp(this, 24), Home.dp(this, 11));
        retryAdBtn.setBackground(Home.rounded(Home.ACCENT, Home.dp(this, 22)));
        retryAdBtn.setFocusable(true);
        retryAdBtn.setOnClickListener(v -> restartAdFlow());
        failBtns.addView(retryAdBtn);

        TextView backAdBtn = new TextView(this);
        backAdBtn.setText("Back");
        backAdBtn.setTextColor(Home.MUTED);
        backAdBtn.setTextSize(15);
        backAdBtn.setPadding(Home.dp(this, 22), Home.dp(this, 11), Home.dp(this, 22), Home.dp(this, 11));
        backAdBtn.setFocusable(true);
        backAdBtn.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams bap = new LinearLayout.LayoutParams(-2, -2);
        bap.leftMargin = Home.dp(this, 12);
        failBtns.addView(backAdBtn, bap);

        loadingOverlay.addView(failBtns, fbp);
        root.addView(loadingOverlay, new FrameLayout.LayoutParams(-1, -1));

        // Top-right Skip countdown pill
        skipBtn = new TextView(this);
        skipBtn.setText("Loading Ad...");
        skipBtn.setTextColor(Color.WHITE);
        skipBtn.setTextSize(14);
        skipBtn.setTypeface(null, Typeface.BOLD);
        skipBtn.setPadding(Home.dp(this, 18), Home.dp(this, 10), Home.dp(this, 18), Home.dp(this, 10));
        skipBtn.setBackground(Home.rounded(0xDD1A1721, Home.dp(this, 24)));
        skipBtn.setFocusable(false);
        skipBtn.setOnClickListener(v -> {
            if (canSkip && !adblockDetected) goNext();
        });
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        sp.setMargins(0, Home.dp(this, 28), Home.dp(this, 18), 0);
        root.addView(skipBtn, sp);

        preloadBadge = new TextView(this);
        preloadBadge.setText("⚡  Preloading Movie...");
        preloadBadge.setTextColor(Home.TEXT);
        preloadBadge.setTextSize(12);
        preloadBadge.setTypeface(null, Typeface.BOLD);
        preloadBadge.setPadding(Home.dp(this, 14), Home.dp(this, 7), Home.dp(this, 14), Home.dp(this, 7));
        preloadBadge.setBackground(Home.rounded(0xDD1A1721, Home.dp(this, 18)));
        preloadBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams pbp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        pbp.setMargins(Home.dp(this, 14), 0, 0, Home.dp(this, 18));
        root.addView(preloadBadge, pbp);

        // Bottom-left Sponsored badge
        TextView badge = new TextView(this);
        badge.setText("HANNUTV Sponsored");
        badge.setTextColor(Color.BLACK);
        badge.setTextSize(11);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(Home.dp(this, 12), Home.dp(this, 5), Home.dp(this, 12), Home.dp(this, 5));
        badge.setBackground(Home.rounded(0xFFFFC107, Home.dp(this, 6)));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        bp.setMargins(Home.dp(this, 18), 0, 0, Home.dp(this, 24));
        root.addView(badge, bp);

        // Full-screen Private DNS / AdBlocker block overlay (100% English)
        LinearLayout blocked = new LinearLayout(this);
        blocked.setOrientation(LinearLayout.VERTICAL);
        blocked.setGravity(Gravity.CENTER);
        blocked.setBackgroundColor(0xFA0E0C13);
        blocked.setPadding(Home.dp(this, 28), 0, Home.dp(this, 28), 0);
        blocked.setClickable(true);

        ImageView bLogo = new ImageView(this);
        bLogo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Home.dp(this, 68), Home.dp(this, 68));
        blp.bottomMargin = Home.dp(this, 16);
        blocked.addView(bLogo, blp);

        TextView bHead = new TextView(this);
        bHead.setText("Private DNS / AdBlocker Detected");
        bHead.setTextColor(Home.ACCENT);
        bHead.setTextSize(20);
        bHead.setTypeface(null, Typeface.BOLD);
        bHead.setGravity(Gravity.CENTER);
        blocked.addView(bHead);

        TextView bt = new TextView(this);
        bt.setText("Cannot connect to the server and playback is disabled.\n\nPlease turn OFF Private DNS or any AdBlocker in your device Settings and press Retry.");
        bt.setTextColor(Color.WHITE);
        bt.setTextSize(15);
        bt.setGravity(Gravity.CENTER);
        bt.setPadding(0, Home.dp(this, 12), 0, Home.dp(this, 22));
        blocked.addView(bt);

        LinearLayout bRow = new LinearLayout(this);
        bRow.setGravity(Gravity.CENTER);
        TextView retryBtn = new TextView(this);
        retryBtn.setText("Retry");
        retryBtn.setTextColor(Color.WHITE);
        retryBtn.setTextSize(15);
        retryBtn.setTypeface(null, Typeface.BOLD);
        retryBtn.setPadding(Home.dp(this, 26), Home.dp(this, 11), Home.dp(this, 26), Home.dp(this, 11));
        retryBtn.setBackground(Home.rounded(Home.ACCENT, Home.dp(this, 22)));
        retryBtn.setFocusable(true);
        retryBtn.setOnClickListener(v -> recheckDns());
        bRow.addView(retryBtn);

        TextView closeBtn = new TextView(this);
        closeBtn.setText("Back");
        closeBtn.setTextColor(Home.MUTED);
        closeBtn.setTextSize(15);
        closeBtn.setPadding(Home.dp(this, 22), Home.dp(this, 11), Home.dp(this, 22), Home.dp(this, 11));
        closeBtn.setFocusable(true);
        closeBtn.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.leftMargin = Home.dp(this, 12);
        bRow.addView(closeBtn, clp);

        blocked.addView(bRow);
        blocked.setVisibility(View.GONE);
        blockOverlay = blocked;
        root.addView(blocked, new FrameLayout.LayoutParams(-1, -1));

        if (!App.tv) {
            root.setOnApplyWindowInsetsListener((v, in) -> {
                int l, t, r, b;
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets bars = in.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                    l = bars.left; t = bars.top; r = bars.right; b = bars.bottom;
                } else {
                    l = in.getSystemWindowInsetLeft();
                    t = in.getSystemWindowInsetTop();
                    r = in.getSystemWindowInsetRight();
                    b = in.getSystemWindowInsetBottom();
                }
                root.setPadding(l, t, r, b);
                return in;
            });
            root.requestApplyInsets();
        }
        setContentView(root);
    }

    private void cancelPendingVerify() {
        if (pendingVerify != null) {
            ui.removeCallbacks(pendingVerify);
            pendingVerify = null;
        }
    }

    private void cancelPendingTimeouts() {
        cancelPendingVerify();
        if (pendingAttemptTimeout != null) {
            ui.removeCallbacks(pendingAttemptTimeout);
            pendingAttemptTimeout = null;
        }
        if (pendingBannerTimeout != null) {
            ui.removeCallbacks(pendingBannerTimeout);
            pendingBannerTimeout = null;
        }
    }

    private void cancelTvFailsafe() {
        if (tvFailsafeSkip != null) {
            ui.removeCallbacks(tvFailsafeSkip);
            tvFailsafeSkip = null;
        }
    }

    /** Verifies real non-zero viewport & visible ad elements (never starts timer on blank or "Information Center"). */
    private void scheduleVerifyAd(WebView v, int checkCount) {
        cancelPendingVerify();
        pendingVerify = () -> {
            if (isFinishing() || adblockDetected || adLoaded || v == null) return;
            v.evaluateJavascript(
                "(function(){"
                + "var vw=document.documentElement?document.documentElement.clientWidth:0;"
                + "var vh=document.documentElement?document.documentElement.clientHeight:0;"
                + "if(vw<120||vh<120) return 'WAIT';"
                + "var txt=((document.body&&document.body.innerText)||'').trim();"
                + "var low=txt.toLowerCase();"
                + "if(low.indexOf('information center')>=0 && low.indexOf('about this resource')>=0) return 'SAFE';"
                + "var vis=0;"
                + "var els=document.querySelectorAll('img,video,iframe,canvas,svg,button,a');"
                + "for(var i=0;i<els.length;i++){"
                + "  var r=els[i].getBoundingClientRect();"
                + "  if(r.width>=24&&r.height>=24){vis++;break;}"
                + "}"
                + "if(vis>0 || txt.length>25) return 'OK';"
                + "return 'WAIT';"
                + "})()",
                res -> {
                    if (isFinishing() || adblockDetected || adLoaded) return;
                    if ("\"SAFE\"".equals(res)) {
                        Log.w(TAG, "Smartlink returned Information Center safe page; switching...");
                        tryNextOrFallback();
                    } else if ("\"OK\"".equals(res)) {
                        revealAdAndStartTimer();
                    } else if (checkCount < 5) {
                        scheduleVerifyAd(v, checkCount + 1);
                    } else {
                        tryNextOrFallback();
                    }
                });
        };
        ui.postDelayed(pendingVerify, checkCount == 0 ? 450 : 750);
    }

    private void startAdOnce() {
        if (adStarted || isFinishing() || adblockDetected) return;
        adStarted = true;
        adWeb.onResume();
        adWeb.resumeTimers();

        if (usingPreloaded) {
            if (preloadedWasReady) {
                revealAdAndStartTimer();
                return;
            }
            scheduleVerifyAd(adWeb, 0);
            pendingAttemptTimeout = () -> {
                if (!adLoaded && !isFinishing() && !adblockDetected) {
                    usingPreloaded = false;
                    tryNextOrFallback();
                }
            };
            ui.postDelayed(pendingAttemptTimeout, 6500L);
            return;
        }
        loadCurrentSmartlink();
    }

    private void restartAdFlow() {
        cancelPendingTimeouts();
        adFailed = false;
        adStarted = false;
        adLoaded = false;
        countdownStarted = false;
        canSkip = false;
        usingPreloaded = false;
        preloadedWasReady = false;
        currentTry = 0;
        timeLeft = HannuConfig.adDurationSec();
        failBtns.setVisibility(View.GONE);
        sponsorBox.removeAllViews();
        sponsorBox.setVisibility(View.GONE);
        loadSpinner.setVisibility(View.VISIBLE);
        statusText.setText("Connecting HANNUTV Sponsored...");
        skipBtn.setText("Loading Ad...");
        skipBtn.setTextColor(Color.WHITE);
        skipBtn.setBackground(Home.rounded(0xDD1A1721, Home.dp(this, 24)));
        skipBtn.setFocusable(false);
        skipBtn.setVisibility(View.VISIBLE);
        adWeb.setVisibility(View.VISIBLE);
        loadingOverlay.setVisibility(View.VISIBLE);
        AdWebHelper.runDirectFast(this::startAdOnce);
    }

    private void loadCurrentSmartlink() {
        if (isFinishing() || adblockDetected) return;
        if (currentTry >= activeLinks.size()) {
            startBannerFallback();
            return;
        }
        String url = activeLinks.get(currentTry);
        adWeb.loadUrl(url, AdWebHelper.refererHeaders());

        final int attempt = currentTry;
        if (pendingAttemptTimeout != null) ui.removeCallbacks(pendingAttemptTimeout);
        pendingAttemptTimeout = () -> {
            if (!adLoaded && currentTry == attempt && !isFinishing() && !adblockDetected) {
                tryNextOrFallback();
            }
        };
        ui.postDelayed(pendingAttemptTimeout, App.tv ? 4500L : 8000L);
    }

    private void tryNextOrFallback() {
        if (adLoaded || isFinishing() || adblockDetected) return;
        cancelPendingTimeouts();
        currentTry++;
        if (currentTry < activeLinks.size()) {
            loadCurrentSmartlink();
        } else {
            startBannerFallback();
        }
    }

    private void revealAdAndStartTimer() {
        if (adLoaded || isFinishing() || adblockDetected) return;
        cancelPendingTimeouts();
        cancelTvFailsafe();
        adLoaded = true;
        loadingOverlay.setVisibility(View.GONE);
        adWeb.setVisibility(View.VISIBLE);
        adWeb.requestLayout();
        adWeb.invalidate();
        startCountdown();
    }

    private void startBannerFallback() {
        if (countdownStarted || isFinishing() || adblockDetected || adFailed) return;
        cancelPendingTimeouts();
        adWeb.setVisibility(View.GONE);
        loadingOverlay.setVisibility(View.VISIBLE);
        loadSpinner.setVisibility(View.VISIBLE);
        statusText.setText("Connecting HANNUTV Sponsored...");
        skipBtn.setText("Loading Ad...");
        sponsorBox.removeAllViews();
        sponsorBox.addView(AdsterraBanner.create(this, () -> {
            if (isFinishing() || adblockDetected || countdownStarted) return;
            cancelPendingTimeouts();
            cancelTvFailsafe();
            adLoaded = true;
            loadSpinner.setVisibility(View.GONE);
            statusText.setText("HANNUTV Sponsored");
            startCountdown();
        }));
        sponsorBox.setVisibility(View.VISIBLE);

        if (!App.tv) {
            pendingBannerTimeout = () -> {
                if (!adLoaded && !countdownStarted && !isFinishing() && !adblockDetected) {
                    adFailed = true;
                    loadSpinner.setVisibility(View.GONE);
                    statusText.setText("Unable to load sponsored ad.\nPlease check your internet connection and tap Retry.");
                    skipBtn.setVisibility(View.GONE);
                    failBtns.setVisibility(View.VISIBLE);
                }
            };
            ui.postDelayed(pendingBannerTimeout, 12000L);
        }
    }

    private void startCountdown() {
        if (countdownStarted || adblockDetected || isFinishing()) return;
        countdownStarted = true;
        timeLeft = HannuConfig.adDurationSec();
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    private void unlockSkipButton() {
        canSkip = true;
        skipBtn.setVisibility(View.VISIBLE);
        skipBtn.setText("Skip Ad  \u25B6");
        skipBtn.setTextColor(Color.BLACK);
        skipBtn.setFocusable(true);
        skipBtn.setFocusableInTouchMode(App.tv);
        GradientDrawable normal = Home.rounded(Color.WHITE, Home.dp(AdActivity.this, 24));
        GradientDrawable focus = Home.rounded(Color.WHITE, Home.dp(AdActivity.this, 24));
        focus.setStroke(Home.dp(AdActivity.this, 3), Home.ACCENT);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, focus);
        bg.addState(new int[0], normal);
        skipBtn.setBackground(bg);
        skipBtn.requestFocus();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || adblockDetected || tickerPaused) return;
            if (timeLeft > 0) {
                skipBtn.setText("Skip in " + timeLeft + "s");
                timeLeft--;
                ui.postDelayed(this, 1000);
            } else {
                unlockSkipButton();
            }
        }
    };

    private void showDnsBlocked() {
        adblockDetected = true;
        cancelPendingTimeouts();
        cancelTvFailsafe();
        ui.removeCallbacks(tick);
        canSkip = false;
        blockOverlay.setVisibility(View.VISIBLE);
        skipBtn.setVisibility(View.GONE);
    }

    private void recheckDns() {
        DnsGuard.check(this, blocked -> {
            if (isFinishing()) return;
            if (blocked) {
                showDnsBlocked();
            } else {
                adblockDetected = false;
                blockOverlay.setVisibility(View.GONE);
                if (App.tv) {
                    cancelTvFailsafe();
                    tvFailsafeSkip = () -> {
                        if (!adLoaded && !countdownStarted && !adblockDetected && !isFinishing() && !navigated) {
                            cancelPendingTimeouts();
                            if (loadSpinner != null) loadSpinner.setVisibility(View.GONE);
                            statusText.setText("HANNUTV Sponsored");
                            unlockSkipButton();
                        }
                    };
                    ui.postDelayed(tvFailsafeSkip, HannuConfig.tvNoAdSkipMs());
                }
                restartAdFlow();
            }
        });
    }

    private final Runnable adblockWatch = new Runnable() {
        @Override public void run() {
            if (isFinishing() || navigated) return;
            DnsGuard.check(AdActivity.this, blocked -> {
                if (isFinishing() || navigated) return;
                if (blocked && !adblockDetected) showDnsBlocked();
            });
            ui.postDelayed(this, 6000);
        }
    };

    @SuppressWarnings("deprecation")
    private void goNext() {
        if (navigated || adblockDetected || isFinishing()) return;
        navigated = true;
        ui.removeCallbacksAndMessages(null);
        StreamPreloader.setStatusListener(null);
        try {
            Intent next = getIntent().getParcelableExtra("next");
            if (next != null) {
                if (preloadingStarted && StreamPreloader.isActive()) {
                    String titleName = Home.cleanDisplayTitle(next.getStringExtra("name"));
                    if (titleName.isEmpty()) titleName = Home.cleanDisplayTitle(next.getStringExtra("title"));
                    Intent playIn = new Intent(this, PlayerActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra("usePreload", true)
                        .putExtra("url", "")
                        .putExtra("title", titleName.isEmpty() ? "HANNUTV" : titleName)
                        .putExtra("site", next.getStringExtra("site"))
                        .putExtra("siteUrl", next.getStringExtra("siteUrl"))
                        .putExtra("poster", next.getStringExtra("poster"))
                        .putExtra("imdb", next.getStringExtra("imdb"))
                        .putExtra("tmdb", next.getStringExtra("tmdb"))
                        .putExtra("year", next.getStringExtra("year"))
                        .putExtra("anime", next.getBooleanExtra("anime", false))
                        .putExtra("series", next.getBooleanExtra("series", false))
                        .putExtra("ghostServer", next.getStringExtra("ghostServer"))
                        .putExtra("season", next.getIntExtra("season", 0))
                        .putExtra("episode", next.getIntExtra("episode", 0));
                    startActivity(playIn);
                } else {
                    startActivity(next);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "goNext error", t);
        }
        finish();
    }

    @Override protected void onResume() {
        super.onResume();
        tickerPaused = false;
        if (adWeb != null) {
            adWeb.onResume();
            adWeb.resumeTimers();
        }
        if (countdownStarted && !canSkip && !adblockDetected && !navigated) {
            ui.removeCallbacks(tick);
            ui.postDelayed(tick, 1000);
        }
        ui.removeCallbacks(adblockWatch);
        ui.postDelayed(adblockWatch, 6000);
    }

    @Override protected void onPause() {
        tickerPaused = true;
        ui.removeCallbacks(tick);
        ui.removeCallbacks(adblockWatch);
        if (adWeb != null) adWeb.onPause();
        super.onPause();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_BACK) {
            if (adblockDetected || adFailed) {
                if (e.getAction() == KeyEvent.ACTION_UP) finish();
                return true;
            }
            if (!canSkip) return true;
        }
        if (App.tv && canSkip && !adblockDetected && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (e.getAction() == KeyEvent.ACTION_UP) goNext();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (adblockDetected || adFailed) { finish(); return; }
        if (canSkip) goNext();
    }

    @Override protected void onDestroy() {
        StreamPreloader.setStatusListener(null);
        StreamPreloader.detachHost(preloaderHost);
        if (!navigated && preloadingStarted) StreamPreloader.cancelAll();
        ui.removeCallbacksAndMessages(null);
        if (adWeb != null) {
            try {
                adWeb.stopLoading();
                adWeb.setWebViewClient(new WebViewClient());
                adWeb.setWebChromeClient(null);
                ViewGroup p = (ViewGroup) adWeb.getParent();
                if (p != null) p.removeView(adWeb);
                adWeb.destroy();
            } catch (Throwable ignored) { }
            adWeb = null;
        }
        super.onDestroy();
    }
}
