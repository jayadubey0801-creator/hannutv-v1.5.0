package me.champdev.weblock;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * Lightweight, privacy-safe live analytics reporter for HANNUTV Admin Panel:
 * - Writes anonymous device ping to Firebase RTDB /analytics/users/<deviceId>.json
 * - Reports platform (mobile/tv), model, Android version, app version, country & city
 * - Heartbeats every 4 minutes while running so Admin Panel shows Live Online, Today, Total & Country stats
 */
final class HannuTelemetry {
    private static final String TAG = "HannuTelemetry";
    private static final String DB_BASE = "https://hannutv-54545-default-rtdb.firebaseio.com/analytics/users";
    private static final String PREF_ID = "telemetryId";
    private static final String PREF_FIRST = "telemetryFirstSeen";
    private static final String PREF_SESSIONS = "telemetrySessions";
    private static final String PREF_GEO_AT = "telemetryGeoAt";
    private static final String PREF_CC = "telemetryCC";
    private static final String PREF_COUNTRY = "telemetryCountry";
    private static final String PREF_CITY = "telemetryCity";
    private static final String ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz";
    private static final long GEO_TTL_MS = 6L * 3600_000L;

    private static volatile boolean started;

    static String deviceId() {
        String id = App.prefs.getString(PREF_ID, "");
        if (id != null && id.length() >= 10) return id;
        SecureRandom rng = new SecureRandom();
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) sb.append(ALPHABET.charAt(rng.nextInt(ALPHABET.length())));
        id = sb.toString();
        App.prefs.edit().putString(PREF_ID, id).apply();
        return id;
    }

    static void start(Context ctx) {
        if (started || ctx == null) return;
        started = true;

        long now = System.currentTimeMillis();
        long first = App.prefs.getLong(PREF_FIRST, 0L);
        if (first <= 0L) {
            first = now;
            App.prefs.edit().putLong(PREF_FIRST, first).apply();
        }
        int sessions = App.prefs.getInt(PREF_SESSIONS, 0) + 1;
        App.prefs.edit().putInt(PREF_SESSIONS, sessions).apply();

        final long firstSeen = first;
        final int sessionCount = sessions;
        final String id = deviceId();

        Thread t = new Thread(() -> {
            while (true) {
                try {
                    refreshGeoIfNeeded();
                    pushPing(id, firstSeen, sessionCount);
                } catch (Throwable e) {
                    Log.w(TAG, "ping warning: " + e.getMessage());
                }
                try { Thread.sleep(4L * 60_000L); } catch (InterruptedException ignored) { break; }
            }
        }, "hannu-telemetry");
        t.setDaemon(true);
        t.start();
    }

    private static void refreshGeoIfNeeded() {
        long now = System.currentTimeMillis();
        long last = App.prefs.getLong(PREF_GEO_AT, 0L);
        if (last > 0L && (now - last) < GEO_TTL_MS && !App.prefs.getString(PREF_COUNTRY, "").isEmpty()) {
            return;
        }
        String cc = "";
        String country = "";
        String city = "";

        // Primary: ipwho.is (fast, free HTTPS JSON)
        String raw = httpGet("https://ipwho.is/");
        if (raw != null && raw.trim().startsWith("{")) {
            try {
                JSONObject o = new JSONObject(raw);
                if (o.optBoolean("success", true)) {
                    cc = o.optString("country_code", "").trim().toUpperCase(Locale.ROOT);
                    country = o.optString("country", "").trim();
                    city = o.optString("city", "").trim();
                }
            } catch (Throwable ignored) { }
        }

        // Fallback: ipapi.co
        if (country.isEmpty()) {
            String raw2 = httpGet("https://ipapi.co/json/");
            if (raw2 != null && raw2.trim().startsWith("{")) {
                try {
                    JSONObject o = new JSONObject(raw2);
                    cc = o.optString("country_code", "").trim().toUpperCase(Locale.ROOT);
                    country = o.optString("country_name", "").trim();
                    city = o.optString("city", "").trim();
                } catch (Throwable ignored) { }
            }
        }

        // Offline/local fallback: device region
        if (cc.length() != 2) cc = App.region();
        if (cc == null || cc.length() != 2) cc = "IN";
        if (country.isEmpty()) {
            country = new Locale("", cc).getDisplayCountry(Locale.ENGLISH);
            if (country == null || country.isEmpty()) country = cc;
        }

        App.prefs.edit()
            .putString(PREF_CC, cc)
            .putString(PREF_COUNTRY, country)
            .putString(PREF_CITY, city)
            .putLong(PREF_GEO_AT, now)
            .apply();
    }

    private static void pushPing(String id, long firstSeen, int sessions) {
        try {
            String cc = App.prefs.getString(PREF_CC, App.region());
            if (cc == null || cc.length() != 2) cc = "IN";
            String country = App.prefs.getString(PREF_COUNTRY, "");
            if (country.isEmpty()) country = new Locale("", cc).getDisplayCountry(Locale.ENGLISH);
            String city = App.prefs.getString(PREF_CITY, "");
            String mfg = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
            String mdl = Build.MODEL == null ? "" : Build.MODEL.trim();
            String device = mdl.toLowerCase(Locale.ROOT).startsWith(mfg.toLowerCase(Locale.ROOT)) ? mdl : (mfg + " " + mdl).trim();

            JSONObject body = new JSONObject()
                .put("id", id)
                .put("platform", App.tv ? "tv" : "mobile")
                .put("model", device)
                .put("android", Build.VERSION.RELEASE != null ? Build.VERSION.RELEASE : "")
                .put("version", Update.installed())
                .put("versionCode", Update.installedCode())
                .put("countryCode", cc)
                .put("country", country)
                .put("city", city)
                .put("firstSeen", firstSeen)
                .put("lastSeen", System.currentTimeMillis())
                .put("sessions", sessions);

            if (App.tv) body.put("tvCode", CloudCast.tvId());

            httpPut("/" + id + ".json", body);
        } catch (Throwable ignored) { }
    }

    private static String httpGet(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(5000);
            c.setReadTimeout(7000);
            c.setRequestProperty("User-Agent", "HANNUTV/1.5");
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

    private static void httpPut(String path, JSONObject body) {
        HttpURLConnection c = null;
        try {
            byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
            c = (HttpURLConnection) new URL(DB_BASE + path).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(data);
            }
            c.getResponseCode();
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
