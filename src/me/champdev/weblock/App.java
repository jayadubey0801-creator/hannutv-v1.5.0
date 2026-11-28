package me.champdev.weblock;

import android.app.Activity;
import android.app.Application;
import android.app.UiModeManager;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.google.firebase.FirebaseApp;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class App extends Application {
    static App app;
    static SharedPreferences prefs;
    static final Handler main = new Handler(Looper.getMainLooper());
    static final ExecutorService io = Executors.newFixedThreadPool(4);
    static boolean tv;
    static String flavor = "";

    static String t(int id, Object... args) {
        return args.length == 0 ? app.getString(id) : app.getString(id, args);
    }

    static String region() {
        String set = prefs.getString("region", "");
        if (!set.isEmpty()) return set.equals("-") ? "" : set;
        String c = "";
        try {
            android.telephony.TelephonyManager tm = app.getSystemService(android.telephony.TelephonyManager.class);
            if (tm != null) c = tm.getNetworkCountryIso();
            if ((c == null || c.isEmpty()) && tm != null) c = tm.getSimCountryIso();
        } catch (RuntimeException ignored) { }
        try {
            if (c == null || c.isEmpty()) c = android.icu.util.TimeZone.getRegion(java.util.TimeZone.getDefault().getID());
        } catch (RuntimeException ignored) { }
        if (c == null || c.length() != 2) c = java.util.Locale.getDefault().getCountry();
        return c.toUpperCase(java.util.Locale.ROOT);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) Home.images.evictAll();
    }

    @Override public void onCreate() {
        super.onCreate();
        app = this;
        prefs = getSharedPreferences("fmhyplay", MODE_PRIVATE);

        try { FirebaseApp.initializeApp(this); } catch (Exception ignored) { }
        HannuConfig.fetchAsync(null);
        AdActivity.init(this);

        try {
            long updated = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
            if (prefs.getLong("brandsFor", 0) != updated) {
                Catalog.file(Catalog.COLLECTIONS).delete();
                prefs.edit().putLong("brandsFor", updated).apply();
            }
        } catch (PackageManager.NameNotFoundException ignored) { }

        try (java.io.InputStream in = getAssets().open("flavor")) {
            byte[] b = new byte[16];
            flavor = new String(b, 0, Math.max(0, in.read(b))).trim();
        } catch (java.io.IOException ignored) { }

        boolean looksLikeTv = getSystemService(UiModeManager.class).getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION
            || !getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
        tv = !flavor.equals("android") && looksLikeTv;

        String old = getSharedPreferences("weblock", MODE_PRIVATE).getString("url", null);
        if (old != null && !prefs.getBoolean("migrated", false)) {
            Sites.addCustom(old);
            prefs.edit().putBoolean("migrated", true).apply();
        }

        if (!prefs.getBoolean("cursorDefault21", false)) {
            prefs.edit().putBoolean("pointer", true).putBoolean("cursorDefault21", true).apply();
        }

        if (prefs.getBoolean("warp", true)) Warp.start();
        io.execute(AdBlock::load);

        if (android.os.Build.VERSION.SDK_INT < 28 || getPackageName().equals(getProcessName())) {
            HannuTelemetry.start(this);
            if (tv) {
                Cast.start(this);
                CloudCast.startTv(this);
            } else {
                Cast.discover(this, () -> main.post(() -> {
                    if (PlayerActivity.current != null) PlayerActivity.current.refreshChips();
                }));
            }
        }

        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            int visible;
            final Runnable idleStop = new Runnable() {
                @Override public void run() {
                    if (visible != 0 || Warp.state != Warp.State.ON) return;
                    if (Downloads.active() > 0) { main.postDelayed(this, 60000); return; }
                    Warp.pause();
                }
            };

            @Override public void onActivityStarted(Activity a) {
                visible++;
                main.removeCallbacks(idleStop);
                if (prefs.getBoolean("warp", true) && Warp.state == Warp.State.OFF) Warp.start();
            }

            @Override public void onActivityStopped(Activity a) {
                if (--visible == 0) main.postDelayed(idleStop, 120000);
            }

            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityResumed(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }
}