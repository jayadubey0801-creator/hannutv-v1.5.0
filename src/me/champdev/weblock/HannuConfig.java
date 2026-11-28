package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Live Firebase Remote Config (/config.json) controlled from HANNUTV Admin Panel:
 * - Global Ads ON/OFF, Banner Ads ON/OFF, IPTV Tab Ads ON/OFF
 * - Ad Countdown Seconds (default 15s) & TV Auto-Skip Seconds (default 10s)
 * - Live Adsterra Smartlink 1 & 2 URLs (overrides hardcoded fallback without APK rebuild)
 * - Live Telegram & Website Support URLs
 * - Maintenance Mode (locks app cleanly with custom admin message)
 */
final class HannuConfig {
    static final String FIREBASE_URL = "https://hannutv-54545-default-rtdb.firebaseio.com/config.json";
    private static final String PREF_CACHE = "hannuConfigJson";
    private static final long TTL_MS = 60_000L;

    private static final ExecutorService pool = Executors.newSingleThreadExecutor();
    private static volatile JSONObject cache;
    private static volatile long fetchedAt;
    private static AlertDialog maintenanceDialog;

    private static JSONObject current() {
        if (cache != null) return cache;
        try {
            String raw = App.prefs.getString(PREF_CACHE, "");
            if (raw != null && raw.trim().startsWith("{")) {
                cache = new JSONObject(raw);
                return cache;
            }
        } catch (Throwable ignored) { }
        return new JSONObject();
    }

    static void invalidate() {
        fetchedAt = 0L;
    }

    static void fetchAsync(Runnable onDone) {
        long now = System.currentTimeMillis();
        if (cache != null && (now - fetchedAt) < TTL_MS) {
            if (onDone != null) App.main.post(onDone);
            return;
        }
        pool.execute(() -> {
            String raw = httpGet(FIREBASE_URL);
            if (raw != null && raw.trim().startsWith("{")) {
                try {
                    JSONObject o = new JSONObject(raw);
                    cache = o;
                    fetchedAt = System.currentTimeMillis();
                    App.prefs.edit().putString(PREF_CACHE, o.toString()).apply();
                } catch (Throwable ignored) { }
            }
            if (onDone != null) App.main.post(onDone);
        });
    }

    static boolean adsEnabled() {
        return current().optBoolean("adsEnabled", true);
    }

    static boolean bannersEnabled() {
        return adsEnabled() && current().optBoolean("bannersEnabled", true);
    }

    static boolean iptvTabAds() {
        return adsEnabled() && current().optBoolean("iptvTabAds", false);
    }

    static int adDurationSec() {
        int v = current().optInt("adDurationSec", 15);
        return Math.max(3, Math.min(60, v));
    }

    static long tvNoAdSkipMs() {
        int sec = current().optInt("tvNoAdSkipSec", 10);
        return Math.max(5, Math.min(30, sec)) * 1000L;
    }

    static List<String> smartlinks() {
        List<String> out = new ArrayList<>();
        JSONObject o = current();
        String s1 = o.optString("smartlink1", "").trim();
        String s2 = o.optString("smartlink2", "").trim();
        if (s1.startsWith("http")) out.add(s1);
        if (s2.startsWith("http") && !s2.equals(s1)) out.add(s2);
        return out;
    }

    static String telegramUrl() {
        String u = current().optString("telegramUrl", "https://t.me/HANNUTV").trim();
        return u.startsWith("http") ? u : "https://t.me/HANNUTV";
    }

    static String websiteUrl() {
        String u = current().optString("websiteUrl", "https://hannutv.blogspot.com/").trim();
        return u.startsWith("http") ? u : "https://hannutv.blogspot.com/";
    }

    static boolean maintenanceEnabled() {
        return current().optBoolean("maintenanceEnabled", false);
    }

    static String maintenanceMsg() {
        String m = current().optString("maintenanceMsg", "").trim();
        return m.isEmpty() ? "HANNUTV is currently under maintenance. Please check back shortly." : m;
    }

    /** Shows or dismisses the Maintenance lock dialog if admin toggled Maintenance Mode in Firebase. */
    static void checkMaintenance(Activity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        if (!maintenanceEnabled()) {
            if (maintenanceDialog != null && maintenanceDialog.isShowing()) {
                try { maintenanceDialog.dismiss(); } catch (Throwable ignored) { }
            }
            maintenanceDialog = null;
            return;
        }
        if (maintenanceDialog != null && maintenanceDialog.isShowing()) return;

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Home.dp(a, 24);
        box.setPadding(p, p, p, Home.dp(a, 18));

        ImageView logo = new ImageView(a);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Home.dp(a, 68), Home.dp(a, 68));
        lp.bottomMargin = Home.dp(a, 14);
        box.addView(logo, lp);

        TextView head = new TextView(a);
        head.setText("Maintenance Notice");
        head.setTextColor(Home.ACCENT);
        head.setTextSize(20);
        head.setTypeface(null, Typeface.BOLD);
        head.setGravity(Gravity.CENTER);
        box.addView(head);

        TextView body = new TextView(a);
        body.setText(maintenanceMsg());
        body.setTextColor(Home.TEXT);
        body.setTextSize(14);
        body.setGravity(Gravity.CENTER);
        body.setPadding(0, Home.dp(a, 12), 0, Home.dp(a, 20));
        box.addView(body);

        TextView retry = new TextView(a);
        retry.setText("Check Again");
        retry.setTextColor(Color.WHITE);
        retry.setTextSize(15);
        retry.setTypeface(null, Typeface.BOLD);
        retry.setPadding(Home.dp(a, 24), Home.dp(a, 11), Home.dp(a, 24), Home.dp(a, 11));
        retry.setBackground(Home.rounded(Home.ACCENT, Home.dp(a, 22)));
        retry.setFocusable(true);
        box.addView(retry);

        AlertDialog dlg = new AlertDialog.Builder(a).setView(box).setCancelable(false).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawable(Home.rounded(Home.CARD, Home.dp(a, 18)));
        retry.setOnClickListener(v -> {
            invalidate();
            fetchAsync(() -> {
                if (!maintenanceEnabled() && dlg.isShowing()) dlg.dismiss();
            });
        });
        maintenanceDialog = dlg;
        dlg.show();
        retry.requestFocus();
    }

    private static String httpGet(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
