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
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.unity3d.ads.IUnityAdsInitializationListener;
import com.unity3d.ads.IUnityAdsLoadListener;
import com.unity3d.ads.IUnityAdsShowListener;
import com.unity3d.ads.UnityAds;
import com.unity3d.ads.UnityAdsShowOptions;

import java.net.InetAddress;

public class AdActivity extends Activity {
    private static final String TAG = "HannuAds";
    static final String GAME_ID = "800405137";
    static final String[] PLACEMENTS = {
        "BP_Interstitial_Android",
        "BP_Rewarded_Android"
    };
    static final String[] PROBE_HOSTS = {"unity3d.com", "unityads.unity3d.com", "config.unityads.unity3d.com"};

    private static volatile boolean initialized;
    private static volatile boolean initializing;
    private static volatile String readyPlacement;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView statusText, skipBtn;
    private View blockOverlay;
    private int timeLeft = 5;
    private boolean canSkip, countdownStarted, adShown, adOpened, navigated, adblockDetected;

    public static void init(Context ctx) {
        try {
            if (UnityAds.isInitialized()) {
                initialized = true;
                preloadNext(0);
                return;
            }
            if (initializing) return;
            initializing = true;
            UnityAds.initialize(ctx.getApplicationContext(), GAME_ID, false, new IUnityAdsInitializationListener() {
                @Override public void onInitializationComplete() {
                    initializing = false;
                    initialized = true;
                    preloadNext(0);
                }
                @Override public void onInitializationFailed(UnityAds.UnityAdsInitializationError err, String msg) {
                    initializing = false;
                    Log.w(TAG, "Unity init failed: " + err + " - " + msg);
                }
            });
        } catch (Throwable t) {
            initializing = false;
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
                }
                @Override public void onUnityAdsFailedToLoad(String id, UnityAds.UnityAdsLoadError err, String msg) {
                    preloadNext(idx + 1);
                }
            });
        } catch (Throwable t) {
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
            checkAdBlocker();
            startUnityFlow();
        } catch (Throwable t) {
            Log.e(TAG, "AdActivity onCreate error", t);
            goNext();
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Home.dp(this, 68), Home.dp(this, 68));
        lp.bottomMargin = Home.dp(this, 18);
        center.addView(logo, lp);

        center.addView(new Home.Spinner(this), new LinearLayout.LayoutParams(Home.dp(this, 40), Home.dp(this, 40)));
        statusText = new TextView(this);
        statusText.setText("Loading Ad...");
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(16);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setPadding(0, Home.dp(this, 14), 0, 0);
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
        ui.postDelayed(() -> {
            if (!adOpened && !isFinishing()) startCountdownIfNeeded();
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
                UnityAds.initialize(getApplicationContext(), GAME_ID, false, new IUnityAdsInitializationListener() {
                    @Override public void onInitializationComplete() {
                        initializing = false;
                        initialized = true;
                        ui.post(() -> loadPlacement(0));
                    }
                    @Override public void onInitializationFailed(UnityAds.UnityAdsInitializationError err, String msg) {
                        initializing = false;
                        Log.w(TAG, "Unity init failed: " + err + " - " + msg);
                        ui.post(() -> startCountdownIfNeeded());
                    }
                });
            }
        } catch (Throwable t) {
            Log.e(TAG, "startUnityFlow error", t);
            startCountdownIfNeeded();
        }
    }

    private void loadPlacement(int idx) {
        if (isFinishing() || adblockDetected || adShown) return;
        if (idx >= PLACEMENTS.length) {
            startCountdownIfNeeded();
            return;
        }
        String p = PLACEMENTS[idx];
        try {
            UnityAds.load(p, new IUnityAdsLoadListener() {
                @Override public void onUnityAdsAdLoaded(String id) {
                    ui.post(() -> showPlacement(id, idx));
                }
                @Override public void onUnityAdsFailedToLoad(String id, UnityAds.UnityAdsLoadError err, String msg) {
                    Log.w(TAG, "Unity load failed (" + id + "): " + err + " - " + msg);
                    ui.post(() -> loadPlacement(idx + 1));
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "Unity load error", t);
            startCountdownIfNeeded();
        }
    }

    private void showPlacement(String placement, int idx) {
        if (isFinishing() || adblockDetected || adShown) return;
        adShown = true;
        try {
            UnityAds.show(this, placement, new UnityAdsShowOptions(), new IUnityAdsShowListener() {
                @Override public void onUnityAdsShowFailure(String id, UnityAds.UnityAdsShowError err, String msg) {
                    Log.w(TAG, "Unity show failed (" + id + "): " + err + " - " + msg);
                    ui.post(() -> {
                        adShown = false;
                        loadPlacement(idx + 1);
                    });
                }
                @Override public void onUnityAdsShowStart(String id) {
                    adOpened = true;
                }
                @Override public void onUnityAdsShowClick(String id) { }
                @Override public void onUnityAdsShowComplete(String id, UnityAds.UnityAdsShowCompletionState state) {
                    preloadNext(0);
                    ui.post(() -> goNext());
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "Unity show error", t);
            adShown = false;
            startCountdownIfNeeded();
        }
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
                    timeLeft = 5;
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
            ui.postDelayed(this::goNext, 800);
            return;
        }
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