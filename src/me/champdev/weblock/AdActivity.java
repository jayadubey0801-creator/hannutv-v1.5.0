package me.champdev.weblock;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.unity3d.ads.IUnityAdsInitializationListener;
import com.unity3d.ads.IUnityAdsLoadListener;
import com.unity3d.ads.IUnityAdsShowListener;
import com.unity3d.ads.UnityAds;
import com.unity3d.ads.UnityAdsShowOptions;

public class AdActivity extends Activity {
    private static final String TAG = "HannuAds";
    static final String GAME_ID = "800405137";
    static final String[] PLACEMENTS = {
        "Interstitial_Android",
        "Rewarded_Android"
    };

    private static volatile boolean initialized;
    private static volatile boolean initializing;
    private static volatile String readyPlacement;
    private static volatile String lastUnityStatus = "init";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView statusText, skipBtn, diagText;
    private LinearLayout sponsorBox;
    private View blockOverlay;
    private int timeLeft = 10;
    private boolean canSkip, countdownStarted, adShown, adOpened, navigated, adblockDetected, unityStarted;

    public static void init(Context ctx) {
        try {
            if (UnityAds.isInitialized()) {
                initialized = true;
                lastUnityStatus = "initialized";
                preloadNext(0);
                return;
            }
            if (initializing) return;
            initializing = true;
            lastUnityStatus = "initializing";
            UnityAds.initialize(ctx.getApplicationContext(), GAME_ID, false, new IUnityAdsInitializationListener() {
                @Override public void onInitializationComplete() {
                    initializing = false;
                    initialized = true;
                    lastUnityStatus = "init_ok";
                    preloadNext(0);
                }
                @Override public void onInitializationFailed(UnityAds.UnityAdsInitializationError err, String msg) {
                    initializing = false;
                    lastUnityStatus = "init_err:" + err;
                    Log.w(TAG, "Unity init failed: " + err + " - " + msg);
                }
            });
        } catch (Throwable t) {
            initializing = false;
            lastUnityStatus = "init_ex";
            Log.e(TAG, "Unity init error", t);
        }
    }

    private static void preloadNext(int idx) {
        if (idx >= PLACEMENTS.length || readyPlacement != null) return;
        String p = PLACEMENTS[idx];
        try {
            UnityAds.load(p, new IUnityAdsLoadListener() {
                @Override public void onUnityAdsAdLoaded(String id) {
                    readyPlacement = id;
                    lastUnityStatus = "ready:" + id;
                }
                @Override public void onUnityAdsFailedToLoad(String id, UnityAds.UnityAdsLoadError err, String msg) {
                    lastUnityStatus = err + "(" + id + ")";
                    Log.w(TAG, "Unity preload failed (" + id + "): " + err + " - " + msg);
                    preloadNext(idx + 1);
                }
            });
        } catch (Throwable t) {
            lastUnityStatus = "load_ex";
            Log.e(TAG, "Unity preload error", t);
        }
    }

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
            // Ensure global WebView timers are NEVER paused (for Unity WebView + Adsterra banner)
            try { new WebView(this).resumeTimers(); } catch (Throwable ignored) { }

            // Instant Private DNS check (<1ms)
            if (DnsGuard.hasKnownPrivateDns(this)) {
                showDnsBlocked();
                return;
            }

            // Run deeper DNS probe in parallel on dedicated fast thread
            DnsGuard.check(this, blocked -> {
                if (isFinishing() || navigated) return;
                if (blocked) showDnsBlocked();
            });

            // Bypass WARP for WebView so Unity Ads & Adsterra connect over user's real network
            Warp.route(false, this::beginAdFlowOnce);
            // Safety kick in case Warp.route callback is delayed
            ui.postDelayed(this::beginAdFlowOnce, 500);
        } catch (Throwable t) {
            Log.e(TAG, "AdActivity onCreate error", t);
            goNext();
        }
    }

    private void beginAdFlowOnce() {
        if (unityStarted || isFinishing() || adblockDetected) return;
        unityStarted = true;
        startUnityFlow();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        center.setPadding(Home.dp(this, 24), 0, Home.dp(this, 24), 0);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Home.dp(this, 76), Home.dp(this, 76));
        lp.bottomMargin = Home.dp(this, 18);
        center.addView(logo, lp);

        center.addView(new Home.Spinner(this), new LinearLayout.LayoutParams(Home.dp(this, 42), Home.dp(this, 42)));

        statusText = new TextView(this);
        statusText.setText("Connecting HANNUTV Sponsored...");
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(17);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(-1, -2);
        stp.topMargin = Home.dp(this, 16);
        center.addView(statusText, stp);

        sponsorBox = new LinearLayout(this);
        sponsorBox.setOrientation(LinearLayout.VERTICAL);
        sponsorBox.setGravity(Gravity.CENTER_HORIZONTAL);
        sponsorBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-1, -2);
        sbp.topMargin = Home.dp(this, 24);
        center.addView(sponsorBox, sbp);

        root.addView(center, new FrameLayout.LayoutParams(-1, -1));

        skipBtn = new TextView(this);
        skipBtn.setText("Connecting...");
        skipBtn.setTextColor(Color.WHITE);
        skipBtn.setTextSize(14);
        skipBtn.setTypeface(null, Typeface.BOLD);
        skipBtn.setPadding(Home.dp(this, 18), Home.dp(this, 10), Home.dp(this, 18), Home.dp(this, 10));
        skipBtn.setBackground(Home.rounded(0xCC22202B, Home.dp(this, 24)));
        skipBtn.setFocusable(false);
        skipBtn.setOnClickListener(v -> {
            if (canSkip && !adblockDetected) goNext();
        });
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        sp.setMargins(0, Home.dp(this, 24), Home.dp(this, 20), 0);
        root.addView(skipBtn, sp);

        TextView badge = new TextView(this);
        badge.setText("HANNUTV Sponsored");
        badge.setTextColor(Color.BLACK);
        badge.setTextSize(11);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(Home.dp(this, 12), Home.dp(this, 5), Home.dp(this, 12), Home.dp(this, 5));
        badge.setBackground(Home.rounded(0xFFFFC107, Home.dp(this, 6)));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        bp.setMargins(Home.dp(this, 20), 0, 0, Home.dp(this, 24));
        root.addView(badge, bp);

        diagText = new TextView(this);
        diagText.setText("");
        diagText.setTextColor(0x55FFFFFF);
        diagText.setTextSize(10);
        FrameLayout.LayoutParams dpLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        dpLp.setMargins(0, 0, Home.dp(this, 16), Home.dp(this, 24));
        root.addView(diagText, dpLp);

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
                unityStarted = false;
                countdownStarted = false;
                timeLeft = 10;
                adShown = false;
                Warp.route(false, this::beginAdFlowOnce);
            }
        });
    }

    private void setDiag(String s) {
        lastUnityStatus = s;
        if (diagText != null) ui.post(() -> diagText.setText(s));
    }

    private void startUnityFlow() {
        setDiag(lastUnityStatus);
        // If Unity ad doesn't open within 6s, start Adsterra Sponsored Banner + 10s skippable countdown
        ui.postDelayed(() -> {
            if (!adOpened && !isFinishing() && !adblockDetected) startSponsoredFallback();
        }, 6000);

        try {
            String cached = readyPlacement;
            if (cached != null) {
                readyPlacement = null;
                showPlacement(cached, 0);
                return;
            }
            if (UnityAds.isInitialized()) {
                initialized = true;
                loadPlacement(0);
            } else {
                setDiag("init...");
                UnityAds.initialize(getApplicationContext(), GAME_ID, false, new IUnityAdsInitializationListener() {
                    @Override public void onInitializationComplete() {
                        initializing = false;
                        initialized = true;
                        setDiag("init_ok");
                        ui.post(() -> loadPlacement(0));
                    }
                    @Override public void onInitializationFailed(UnityAds.UnityAdsInitializationError err, String msg) {
                        initializing = false;
                        setDiag("init:" + err);
                        Log.w(TAG, "Unity init failed: " + err + " - " + msg);
                        ui.post(() -> startSponsoredFallback());
                    }
                });
            }
        } catch (Throwable t) {
            setDiag("ex");
            Log.e(TAG, "startUnityFlow error", t);
            startSponsoredFallback();
        }
    }

    private void loadPlacement(int idx) {
        if (isFinishing() || adblockDetected || adShown) return;
        if (idx >= PLACEMENTS.length) {
            startSponsoredFallback();
            return;
        }
        String p = PLACEMENTS[idx];
        setDiag("load:" + p);
        try {
            UnityAds.load(p, new IUnityAdsLoadListener() {
                @Override public void onUnityAdsAdLoaded(String id) {
                    setDiag("loaded:" + id);
                    ui.post(() -> showPlacement(id, idx));
                }
                @Override public void onUnityAdsFailedToLoad(String id, UnityAds.UnityAdsLoadError err, String msg) {
                    setDiag(err + ":" + id);
                    Log.w(TAG, "Unity load failed (" + id + "): " + err + " - " + msg);
                    ui.post(() -> loadPlacement(idx + 1));
                }
            });
        } catch (Throwable t) {
            setDiag("load_ex");
            Log.e(TAG, "Unity load error", t);
            startSponsoredFallback();
        }
    }

    private void showPlacement(String placement, int idx) {
        if (isFinishing() || adblockDetected || adShown) return;
        adShown = true;
        try {
            UnityAds.show(this, placement, new UnityAdsShowOptions(), new IUnityAdsShowListener() {
                @Override public void onUnityAdsShowFailure(String id, UnityAds.UnityAdsShowError err, String msg) {
                    setDiag("show:" + err);
                    Log.w(TAG, "Unity show failed (" + id + "): " + err + " - " + msg);
                    ui.post(() -> {
                        adShown = false;
                        loadPlacement(idx + 1);
                    });
                }
                @Override public void onUnityAdsShowStart(String id) {
                    adOpened = true;
                    setDiag("showing");
                }
                @Override public void onUnityAdsShowClick(String id) { }
                @Override public void onUnityAdsShowComplete(String id, UnityAds.UnityAdsShowCompletionState state) {
                    preloadNext(0);
                    ui.post(() -> goNext());
                }
            });
        } catch (Throwable t) {
            setDiag("show_ex");
            Log.e(TAG, "Unity show error", t);
            adShown = false;
            startSponsoredFallback();
        }
    }

    private void startSponsoredFallback() {
        if (countdownStarted || adblockDetected || isFinishing() || adOpened) return;
        countdownStarted = true;
        statusText.setText("HANNUTV Sponsored");
        if (sponsorBox.getChildCount() == 0) {
            sponsorBox.addView(AdsterraBanner.create(this));
        }
        sponsorBox.setVisibility(View.VISIBLE);
        ui.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || adblockDetected || adOpened) return;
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
        if (adOpened && !navigated && !adblockDetected) {
            preloadNext(0);
            ui.postDelayed(this::goNext, 500);
            return;
        }
        ui.removeCallbacks(adblockWatch);
        ui.postDelayed(adblockWatch, 6000);
    }

    @Override protected void onPause() {
        ui.removeCallbacks(adblockWatch);
        super.onPause();
    }

    /** Back button is strictly locked while ad is loading and during the 10-second countdown. */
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
        super.onDestroy();
    }
}
