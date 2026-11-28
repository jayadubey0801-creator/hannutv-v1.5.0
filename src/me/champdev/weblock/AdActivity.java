package me.champdev.weblock;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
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
 * 100% Adsterra Full-Screen 15-Second Skippable Ad Activity:
 * - Minimum 15-second countdown (Skip in 15s -> Skip Ad)
 * - Timer NEVER starts until an actual ad is confirmed loaded & visibly rendered on screen
 * - Skips redirect hops and Adsterra's dummy "Information Center" safe page automatically
 * - Back button is strictly locked while loading AND during the full 15-second countdown
 * - Strictly blocks playback if Private DNS / AdBlocker is ON
 */
public class AdActivity extends Activity {
    private static final String TAG = "HannuAds";
    private static final int AD_DURATION_SEC = 15;

    // <-- Yahan apne Active Smartlink_1 aur Smartlink_2 ke COPY LINK URLs paste karo -->
    static final String[] SMARTLINKS = {
        "https://auctionr.org/4/7f69e3c1e8d8d7702a74f619d3514525",
        "https://asiafilm.org/4/6a0072dfddbd45e6f448fa2a00d2df90"
    };

    private static int nextLinkIdx = 0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView adWeb;
    private LinearLayout loadingOverlay, sponsorBox, failBtns;
    private View loadSpinner;
    private TextView statusText, skipBtn;
    private View blockOverlay;

    private final List<String> activeLinks = new ArrayList<>();
    private int currentTry = 0;
    private int timeLeft = AD_DURATION_SEC;
    private boolean canSkip, countdownStarted, adLoaded, navigated, adblockDetected, adStarted, adFailed;
    private boolean tickerPaused;

    private Runnable pendingVerify;
    private Runnable pendingAttemptTimeout;
    private Runnable pendingBannerTimeout;

    /** Kept so App.java compiles cleanly without Unity Ads SDK. */
    public static void init(Context ctx) { }

    public static void launch(Activity from, Intent nextIntent) {
        if (from == null || nextIntent == null) return;
        try {
            Intent i = new Intent(from, AdActivity.class);
            i.putExtra("next", nextIntent);
            from.startActivity(i);
        } catch (Throwable t) {
            Log.e(TAG, "AdActivity launch failed", t);
            try { from.startActivity(nextIntent); } catch (Throwable ignored) { }
        }
    }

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
            Warp.route(false, this::startAdOnce);
            ui.postDelayed(this::startAdOnce, 500);
        } catch (Throwable t) {
            Log.e(TAG, "AdActivity onCreate error", t);
            goNext();
        }
    }

    private void collectLinks() {
        activeLinks.clear();
        List<String> valid = new ArrayList<>();
        for (String u : SMARTLINKS) {
            if (u != null && u.trim().startsWith("http")) valid.add(u.trim());
        }
        if (valid.isEmpty()) return;
        int start = Math.abs(nextLinkIdx++) % valid.size();
        for (int i = 0; i < valid.size(); i++) {
            activeLinks.add(valid.get((start + i) % valid.size()));
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A090E);

        adWeb = new WebView(this);
        adWeb.setBackgroundColor(0xFF0A090E);
        adWeb.setVisibility(View.INVISIBLE);
        AdWebHelper.configureChromeLike(adWeb, true);

        adWeb.setWebChromeClient(new WebChromeClient() {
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

        adWeb.setWebViewClient(new WebViewClient() {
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
                // Cancel any pending verification from an intermediate redirect hop so timer NEVER starts early
                cancelPendingVerify();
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
        root.addView(adWeb, new FrameLayout.LayoutParams(-1, -1));

        // Dark loading overlay: stays visible until a real ad is confirmed rendered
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

        // Retry / Back buttons shown ONLY if all ad attempts fail (e.g. no internet)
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

        // Top-right Skip countdown pill (shows "Loading Ad..." until real ad renders, then counts 15s -> 0s)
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

        // Full-screen Private DNS / AdBlocker block overlay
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
        bHead.setText("Private DNS / AdBlocker Detected!");
        bHead.setTextColor(Home.ACCENT);
        bHead.setTextSize(20);
        bHead.setTypeface(null, Typeface.BOLD);
        bHead.setGravity(Gravity.CENTER);
        blocked.addView(bHead);

        TextView bt = new TextView(this);
        bt.setText("Server connect nahi ho sakta aur movie play nahi hogi.\n\nPlease phone Settings mein Private DNS / AdGuard OFF karein aur Retry dabaye.");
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

    /** Confirms the loaded WebView page is an actual visible ad (not a redirect stub or "Information Center") before starting the 15s timer. */
    private void scheduleVerifyAd(WebView v, int checkCount) {
        cancelPendingVerify();
        pendingVerify = () -> {
            if (isFinishing() || adblockDetected || adLoaded || v == null) return;
            v.evaluateJavascript(
                "(function(){"
                + "var txt=((document.body&&document.body.innerText)||'').trim();"
                + "var low=txt.toLowerCase();"
                + "if(low.indexOf('information center')>=0 && low.indexOf('about this resource')>=0) return 'SAFE';"
                + "var media=document.querySelectorAll('img,video,iframe,canvas,svg,button,a').length;"
                + "var h=Math.max(document.body?document.body.scrollHeight:0,document.documentElement?document.documentElement.scrollHeight:0);"
                + "if((txt.length>30 || media>=2) && h>80) return 'OK';"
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
        ui.postDelayed(pendingVerify, checkCount == 0 ? 900 : 1000);
    }

    private void startAdOnce() {
        if (adStarted || isFinishing() || adblockDetected) return;
        adStarted = true;
        adWeb.onResume();
        adWeb.resumeTimers();
        loadCurrentSmartlink();
    }

    private void restartAdFlow() {
        cancelPendingTimeouts();
        adFailed = false;
        adStarted = false;
        adLoaded = false;
        countdownStarted = false;
        canSkip = false;
        currentTry = 0;
        timeLeft = AD_DURATION_SEC;
        failBtns.setVisibility(View.GONE);
        sponsorBox.removeAllViews();
        sponsorBox.setVisibility(View.GONE);
        loadSpinner.setVisibility(View.VISIBLE);
        statusText.setText("Connecting HANNUTV Sponsored...");
        skipBtn.setText("Loading Ad...");
        skipBtn.setVisibility(View.VISIBLE);
        adWeb.setVisibility(View.INVISIBLE);
        loadingOverlay.setVisibility(View.VISIBLE);
        Warp.route(false, this::startAdOnce);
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
        ui.postDelayed(pendingAttemptTimeout, 10000);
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
        adLoaded = true;
        loadingOverlay.setVisibility(View.GONE);
        adWeb.setVisibility(View.VISIBLE);
        startCountdown();
    }

    /** Fallback to Anti-Adblock Banner — countdown STILL waits until the banner actually renders an ad element! */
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
            if (pendingBannerTimeout != null) {
                ui.removeCallbacks(pendingBannerTimeout);
                pendingBannerTimeout = null;
            }
            adLoaded = true;
            loadSpinner.setVisibility(View.GONE);
            statusText.setText("HANNUTV Sponsored");
            startCountdown();
        }));
        sponsorBox.setVisibility(View.VISIBLE);

        // If even banner fails to render after 14s (no network / blocked), offer Retry Ad instead of skipping without ad
        pendingBannerTimeout = () -> {
            if (!adLoaded && !countdownStarted && !isFinishing() && !adblockDetected) {
                adFailed = true;
                loadSpinner.setVisibility(View.GONE);
                statusText.setText("Ad load nahi ho paya.\nInternet check karein aur Retry dabaye.");
                skipBtn.setVisibility(View.GONE);
                failBtns.setVisibility(View.VISIBLE);
            }
        };
        ui.postDelayed(pendingBannerTimeout, 14000);
    }

    private void startCountdown() {
        if (countdownStarted || adblockDetected || isFinishing()) return;
        countdownStarted = true;
        timeLeft = AD_DURATION_SEC;
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || adblockDetected || tickerPaused) return;
            if (timeLeft > 0) {
                skipBtn.setText("Skip in " + timeLeft + "s");
                timeLeft--;
                ui.postDelayed(this, 1000);
            } else {
                canSkip = true;
                skipBtn.setText("Skip Ad  \u25B6");
                skipBtn.setTextColor(Color.BLACK);
                skipBtn.setFocusable(true);
                GradientDrawable normal = Home.rounded(Color.WHITE, Home.dp(AdActivity.this, 24));
                GradientDrawable focus = Home.rounded(Color.WHITE, Home.dp(AdActivity.this, 24));
                focus.setStroke(Home.dp(AdActivity.this, 3), Home.ACCENT);
                StateListDrawable bg = new StateListDrawable();
                bg.addState(new int[]{android.R.attr.state_focused}, focus);
                bg.addState(new int[0], normal);
                skipBtn.setBackground(bg);
                skipBtn.requestFocus();
            }
        }
    };

    private void showDnsBlocked() {
        adblockDetected = true;
        cancelPendingTimeouts();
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
        try {
            Intent next = getIntent().getParcelableExtra("next");
            if (next != null) startActivity(next);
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

    /** Back button is strictly locked while ad is loading and during the full 15-second countdown. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (adblockDetected || adFailed) {
                if (e.getAction() == KeyEvent.ACTION_UP) finish();
                return true;
            }
            if (!canSkip) return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (adblockDetected || adFailed) { finish(); return; }
        if (canSkip) goNext();
    }

    @Override protected void onDestroy() {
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
