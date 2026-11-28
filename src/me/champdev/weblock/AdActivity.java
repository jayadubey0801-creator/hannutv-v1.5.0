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
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 100% Adsterra Full-Screen 10-Second Skippable Ad Activity (no Play Store / Unity Ads required).
 * - Shows "Connecting HANNUTV Sponsored..." until ad loads.
 * - Strictly locks Back button during loading and 10-second countdown.
 * - Blocks playback completely if Private DNS / AdBlocker is detected.
 */
public class AdActivity extends Activity {
    private static final String TAG = "HannuAds";

    // <-- Yahan apna Adsterra Active Smartlink_1 URL paste karo (COPY LINK button se) -->
    static final String SMARTLINK_URL = "https://asiafilm.org/4/6a0072dfddbd45e6f448fa2a00d2df90";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView adWeb;
    private LinearLayout loadingOverlay, sponsorBox;
    private TextView statusText, skipBtn;
    private View blockOverlay;

    private int timeLeft = 10;
    private boolean canSkip, countdownStarted, adLoaded, navigated, adblockDetected, adStarted;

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
        try {
            buildUi();
            if (DnsGuard.hasKnownPrivateDns(this)) {
                showDnsBlocked();
                return;
            }
            DnsGuard.check(this, blocked -> {
                if (isFinishing() || navigated) return;
                if (blocked) showDnsBlocked();
            });
            // Bypass WARP so Adsterra sees real user IP and serves real live ads
            Warp.route(false, this::startAdOnce);
            ui.postDelayed(this::startAdOnce, 500);
        } catch (Throwable t) {
            Log.e(TAG, "AdActivity onCreate error", t);
            goNext();
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Full-screen WebView for Adsterra Smartlink
        adWeb = new WebView(this);
        adWeb.setBackgroundColor(Color.BLACK);
        adWeb.setVisibility(View.INVISIBLE);
        WebSettings s = adWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString().replace("; wv", "").replace(" Version/4.0", ""));
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(adWeb, true);
        adWeb.setWebChromeClient(new WebChromeClient());
        adWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                // Allow normal http/https ad redirects inside the ad WebView
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    if (r.hasGesture() && adLoaded) {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
                        } catch (Exception ignored) { }
                        return true;
                    }
                    return false;
                }
                // Block forced intent:// or market:// redirects while user is watching the 10s ad
                return true;
            }

            @Override public void onPageStarted(WebView v, String url, Bitmap favicon) {
                if (url != null && url.startsWith("http") && !adLoaded) {
                    ui.postDelayed(() -> revealAdAndStartTimer(), 1200);
                }
            }

            @Override public void onPageFinished(WebView v, String url) {
                revealAdAndStartTimer();
            }

            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame() && !adLoaded) {
                    startBannerFallback();
                }
            }
        });
        root.addView(adWeb, new FrameLayout.LayoutParams(-1, -1));

        // Loading overlay: "Connecting HANNUTV Sponsored..."
        loadingOverlay = new LinearLayout(this);
        loadingOverlay.setOrientation(LinearLayout.VERTICAL);
        loadingOverlay.setGravity(Gravity.CENTER);
        loadingOverlay.setBackgroundColor(Color.BLACK);
        loadingOverlay.setPadding(Home.dp(this, 24), 0, Home.dp(this, 24), 0);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Home.dp(this, 76), Home.dp(this, 76));
        lp.bottomMargin = Home.dp(this, 18);
        loadingOverlay.addView(logo, lp);

        loadingOverlay.addView(new Home.Spinner(this), new LinearLayout.LayoutParams(Home.dp(this, 42), Home.dp(this, 42)));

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
        sbp.topMargin = Home.dp(this, 24);
        loadingOverlay.addView(sponsorBox, sbp);

        root.addView(loadingOverlay, new FrameLayout.LayoutParams(-1, -1));

        // Top-right Skip countdown pill
        skipBtn = new TextView(this);
        skipBtn.setText("Connecting...");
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

    private void startAdOnce() {
        if (adStarted || isFinishing() || adblockDetected) return;
        adStarted = true;
        adWeb.onResume();
        adWeb.resumeTimers();

        if (SMARTLINK_URL.startsWith("http")) {
            adWeb.loadUrl(SMARTLINK_URL);
            // If Smartlink takes > 4.5s to finish loading, reveal ad or fallback so user never gets stuck
            ui.postDelayed(() -> {
                if (!adLoaded && !isFinishing() && !adblockDetected) {
                    if (adWeb.getProgress() >= 30) revealAdAndStartTimer();
                    else startBannerFallback();
                }
            }, 4500);
        } else {
            // Smartlink URL not pasted yet -> show Anti-Adblock Banner + 10s skippable countdown
            startBannerFallback();
        }
    }

    private void revealAdAndStartTimer() {
        if (adLoaded || isFinishing() || adblockDetected) return;
        adLoaded = true;
        loadingOverlay.setVisibility(View.GONE);
        adWeb.setVisibility(View.VISIBLE);
        startCountdown();
    }

    private void startBannerFallback() {
        if (countdownStarted || isFinishing() || adblockDetected) return;
        adLoaded = true;
        statusText.setText("HANNUTV Sponsored");
        if (sponsorBox.getChildCount() == 0) {
            sponsorBox.addView(AdsterraBanner.create(this));
        }
        sponsorBox.setVisibility(View.VISIBLE);
        startCountdown();
    }

    private void startCountdown() {
        if (countdownStarted || adblockDetected || isFinishing()) return;
        countdownStarted = true;
        ui.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || adblockDetected) return;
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
                skipBtn.setVisibility(View.VISIBLE);
                adStarted = false;
                adLoaded = false;
                countdownStarted = false;
                timeLeft = 10;
                Warp.route(false, this::startAdOnce);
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
        if (adWeb != null) {
            adWeb.onResume();
            adWeb.resumeTimers();
        }
        ui.removeCallbacks(adblockWatch);
        ui.postDelayed(adblockWatch, 6000);
    }

    @Override protected void onPause() {
        ui.removeCallbacks(adblockWatch);
        if (adWeb != null) adWeb.onPause();
        super.onPause();
    }

    /** Back button is strictly locked during ad loading and the 10-second countdown. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (adblockDetected) {
                if (e.getAction() == KeyEvent.ACTION_UP) finish();
                return true;
            }
            if (!canSkip) return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (adblockDetected) { finish(); return; }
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
