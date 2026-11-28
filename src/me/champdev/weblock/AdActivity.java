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
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.unity3d.ads.IUnityAdsInitializationListener;
import com.unity3d.ads.IUnityAdsLoadListener;
import com.unity3d.ads.IUnityAdsShowListener;
import com.unity3d.ads.UnityAds;
import com.unity3d.ads.UnityAdsShowOptions;

import java.net.InetAddress;

public class AdActivity extends Activity {
    static final String GAME_ID = "800405137";
    static final String INTERSTITIAL = "BP_Interstitial_Android";
    static final String REWARDED = "BP_Rewarded_Android";
    static final String[] PROBE_HOSTS = {"unity3d.com", "unityads.unity3d.com", "config.unityads.unity3d.com"};

    private static volatile boolean initialized;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView statusText, skipBtn;
    private View blockOverlay;
    private int timeLeft = 10;
    private boolean canSkip, countdownStarted, adShown, navigated, adblockDetected;

    public static void init(Context ctx) {
        if (initialized || UnityAds.isInitialized()) {
            initialized = true;
            return;
        }
        UnityAds.initialize(ctx.getApplicationContext(), GAME_ID, false, new IUnityAdsInitializationListener() {
            @Override public void onInitializationComplete() { initialized = true; }
            @Override public void onInitializationFailed(UnityAds.UnityAdsInitializationError err, String msg) { }
        });
    }

    public static void launch(Activity from, Intent nextIntent) {
        Intent i = new Intent(from, AdActivity.class);
        i.putExtra("next", nextIntent);
        from.startActivity(i);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        checkAdBlocker();
        startUnityFlow();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        center.addView(new Home.Spinner(this), new LinearLayout.LayoutParams(Home.dp(this, 44), Home.dp(this, 44)));
        statusText = new TextView(this);
        statusText.setText("Loading Ad...");
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(16);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setPadding(0, Home.dp(this, 16), 0, 0);
        center.addView(statusText);
        root.addView(center, new FrameLayout.LayoutParams(-1, -1));

        skipBtn = new TextView(this);
        skipBtn.setText("Loading Ad...");
        skipBtn.setTextColor(Color.WHITE);
        skipBtn.setTextSize(14);
        skipBtn.setTypeface(null, Typeface.BOLD);
        skipBtn.setPadding(Home.dp(this, 18), Home.dp(this, 10), Home.dp(this, 18), Home.dp(this, 10));
        skipBtn.setBackground(Home.rounded(0xCC000000, Home.dp(this, 24)));
        skipBtn.setFocusable(true);
        skipBtn.setOnClickListener(v -> {
            if (canSkip && !adblockDetected) goNext();
        });
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        sp.setMargins(0, Home.dp(this, 24), Home.dp(this, 20), 0);
        root.addView(skipBtn, sp);

        TextView badge = new TextView(this);
        badge.setText("Ad");
        badge.setTextColor(Color.BLACK);
        badge.setTextSize(12);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(Home.dp(this, 12), Home.dp(this, 5), Home.dp(this, 12), Home.dp(this, 5));
        badge.setBackground(Home.rounded(0xFFFFC107, Home.dp(this, 4)));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        bp.setMargins(Home.dp(this, 20), 0, 0, Home.dp(this, 24));
        root.addView(badge, bp);

        LinearLayout blocked = new LinearLayout(this);
        blocked.setOrientation(LinearLayout.VERTICAL);
        blocked.setGravity(Gravity.CENTER);
        blocked.setBackgroundColor(0xFA000000);
        TextView bt = new TextView(this);
        bt.setText("AdBlocker Detected!\n\nPlease turn off Private DNS / AdGuard\nto continue watching.");
        bt.setTextColor(Color.WHITE);
        bt.setTextSize(18);
        bt.setGravity(Gravity.CENTER);
        bt.setPadding(Home.dp(this, 24), 0, Home.dp(this, 24), 0);
        blocked.addView(bt);
        blocked.setVisibility(View.GONE);
        blockOverlay = blocked;
        root.addView(blocked, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
    }

    private void startUnityFlow() {
        if (!UnityAds.isInitialized()) {
            UnityAds.initialize(getApplicationContext(), GAME_ID, false, new IUnityAdsInitializationListener() {
                @Override public void onInitializationComplete() {
                    initialized = true;
                    ui.post(() -> loadInterstitial());
                }
                @Override public void onInitializationFailed(UnityAds.UnityAdsInitializationError err, String msg) {
                    ui.post(() -> startCountdownIfNeeded());
                }
            });
            ui.postDelayed(() -> { if (!adShown) startCountdownIfNeeded(); }, 7000);
        } else {
            loadInterstitial();
        }
    }

    private void loadInterstitial() {
        if (isFinishing() || adblockDetected || adShown) return;
        UnityAds.load(INTERSTITIAL, new IUnityAdsLoadListener() {
            @Override public void onUnityAdsAdLoaded(String id) {
                ui.post(() -> showPlacement(INTERSTITIAL, true));
            }
            @Override public void onUnityAdsFailedToLoad(String id, UnityAds.UnityAdsLoadError err, String msg) {
                ui.post(() -> loadRewardedFallback());
            }
        });
    }

    private void loadRewardedFallback() {
        if (isFinishing() || adblockDetected || adShown) return;
        UnityAds.load(REWARDED, new IUnityAdsLoadListener() {
            @Override public void onUnityAdsAdLoaded(String id) {
                ui.post(() -> showPlacement(REWARDED, false));
            }
            @Override public void onUnityAdsFailedToLoad(String id, UnityAds.UnityAdsLoadError err, String msg) {
                ui.post(() -> startCountdownIfNeeded());
            }
        });
    }

    private void showPlacement(String placement, boolean fallbackToRewarded) {
        if (isFinishing() || adblockDetected || adShown) return;
        adShown = true;
        startCountdownIfNeeded();
        UnityAds.show(this, placement, new UnityAdsShowOptions(), new IUnityAdsShowListener() {
            @Override public void onUnityAdsShowFailure(String id, UnityAds.UnityAdsShowError err, String msg) {
                ui.post(() -> {
                    adShown = false;
                    if (fallbackToRewarded) loadRewardedFallback();
                    else startCountdownIfNeeded();
                });
            }
            @Override public void onUnityAdsShowStart(String id) { ui.post(() -> startCountdownIfNeeded()); }
            @Override public void onUnityAdsShowClick(String id) { }
            @Override public void onUnityAdsShowComplete(String id, UnityAds.UnityAdsShowCompletionState state) {
                ui.post(() -> goNext());
            }
        });
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || adblockDetected) return;
            if (timeLeft > 0) {
                skipBtn.setText("Skip in " + timeLeft);
                timeLeft--;
                ui.postDelayed(this, 1000);
            } else {
                canSkip = true;
                skipBtn.setText("Skip Ad  \u25B6");
                skipBtn.setTextColor(Color.BLACK);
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

    private void startCountdownIfNeeded() {
        if (countdownStarted || adblockDetected || isFinishing()) return;
        countdownStarted = true;
        statusText.setText("Preparing your stream...");
        ui.post(tick);
    }

    private final Runnable adblockWatch = new Runnable() {
        @Override public void run() {
            if (isFinishing() || navigated) return;
            checkAdBlocker();
            ui.postDelayed(this, 4000);
        }
    };

    private void checkAdBlocker() {
        App.io.execute(() -> {
            boolean blocked = false;
            for (String host : PROBE_HOSTS) {
                try {
                    for (InetAddress a : InetAddress.getAllByName(host)) {
                        String ip = a.getHostAddress();
                        if (a.isLoopbackAddress() || "0.0.0.0".equals(ip) || "::".equals(ip)) {
                            blocked = true;
                            break;
                        }
                    }
                } catch (Exception ignored) { }
                if (blocked) break;
            }
            boolean isBlocked = blocked;
            ui.post(() -> {
                if (isFinishing()) return;
                if (isBlocked && !adblockDetected) {
                    adblockDetected = true;
                    ui.removeCallbacks(tick);
                    canSkip = false;
                    blockOverlay.setVisibility(View.VISIBLE);
                    skipBtn.setVisibility(View.GONE);
                } else if (!isBlocked && adblockDetected) {
                    adblockDetected = false;
                    blockOverlay.setVisibility(View.GONE);
                    skipBtn.setVisibility(View.VISIBLE);
                    countdownStarted = false;
                    timeLeft = 10;
                    adShown = false;
                    startUnityFlow();
                }
            });
        });
    }

    @SuppressWarnings("deprecation")
    private void goNext() {
        if (navigated || adblockDetected || isFinishing()) return;
        navigated = true;
        ui.removeCallbacksAndMessages(null);
        Intent next = getIntent().getParcelableExtra("next");
        if (next != null) startActivity(next);
        finish();
    }

    @Override protected void onResume() {
        super.onResume();
        ui.removeCallbacks(adblockWatch);
        ui.postDelayed(adblockWatch, 4000);
    }

    @Override protected void onPause() {
        ui.removeCallbacks(adblockWatch);
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (canSkip && !adblockDetected) goNext();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
