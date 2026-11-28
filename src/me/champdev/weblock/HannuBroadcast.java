package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Live Firebase Broadcast Notifications & Home Announcement Bar controlled from HANNUTV Admin Panel:
 * - Reads /broadcasts.json -> fires real Android status-bar notifications + sleek Mobile/TV in-app popups
 * - Reads /announcement.json -> renders a live pinned announcement banner on Home
 */
final class HannuBroadcast {
    private static final String DB_BASE = "https://hannutv-54545-default-rtdb.firebaseio.com";
    private static final String CHANNEL_ID = "hannutv_broadcasts";
    private static final String PREF_LAST_ID = "lastBroadcastId";
    private static final String PREF_HISTORY = "broadcastHistory";
    private static final String PREF_ANN_CACHE = "announcementCache";
    private static final long CHECK_INTERVAL_MS = 45_000L;

    private static final ExecutorService pool = Executors.newCachedThreadPool();
    private static volatile long lastCheckedAt;
    private static volatile boolean popupShowing;

    static final class Msg {
        long id;
        String title = "";
        String body = "";
        String target = "all";   // all | mobile | tv
        String url = "";
        String buttonText = "";
        long time;
    }

    static final class Announcement {
        boolean enabled;
        String text = "";
        String url = "";
        String color = "#FF3B5C";
    }

    static void invalidate() {
        lastCheckedAt = 0L;
    }

    /** Checks Firebase /broadcasts.json and triggers system notification + popup for any new admin message. */
    static void checkAndShow(Activity a) {
        if (a == null || a.isFinishing()) return;
        long now = System.currentTimeMillis();
        if ((now - lastCheckedAt) < CHECK_INTERVAL_MS) return;
        lastCheckedAt = now;

        Context appCtx = a.getApplicationContext();
        pool.execute(() -> {
            String raw = httpGet(DB_BASE + "/broadcasts.json");
            if (raw == null || !raw.trim().startsWith("{")) return;
            List<Msg> list = parseBroadcasts(raw);
            if (list.isEmpty()) return;

            long lastSeen = App.prefs.getLong(PREF_LAST_ID, 0L);
            long cutoff = System.currentTimeMillis() - 48L * 3600_000L;
            Msg newestUnseen = null;
            long maxId = lastSeen;

            for (Msg m : list) {
                if (!matchesPlatform(m.target)) continue;
                if (m.id > maxId) maxId = m.id;
                if (m.id > lastSeen && (m.time <= 0L || m.time >= cutoff)) {
                    if (newestUnseen == null || m.id > newestUnseen.id) newestUnseen = m;
                }
            }

            saveHistory(list);
            if (maxId > lastSeen) {
                App.prefs.edit().putLong(PREF_LAST_ID, maxId).apply();
            }

            if (newestUnseen != null) {
                final Msg showMsg = newestUnseen;
                postSystemNotification(appCtx, showMsg);
                App.main.post(() -> showInAppPopup(a, showMsg));
            }
        });
    }

    /** Fetches live /announcement.json and renders the Home Announcement bar if enabled. */
    static void renderAnnouncement(Home home, LinearLayout slot) {
        if (home == null || slot == null) return;
        // Draw cached first for zero flicker
        Announcement cached = parseAnnouncement(App.prefs.getString(PREF_ANN_CACHE, ""));
        drawAnnouncement(home, slot, cached);

        pool.execute(() -> {
            String raw = httpGet(DB_BASE + "/announcement.json");
            if (raw == null) return;
            App.prefs.edit().putString(PREF_ANN_CACHE, raw).apply();
            Announcement ann = parseAnnouncement(raw);
            App.main.post(() -> {
                if (!home.isFinishing()) drawAnnouncement(home, slot, ann);
            });
        });
    }

    private static void drawAnnouncement(Home home, LinearLayout slot, Announcement ann) {
        slot.removeAllViews();
        if (ann == null || !ann.enabled || ann.text.isEmpty()) {
            slot.setVisibility(View.GONE);
            return;
        }
        slot.setVisibility(View.VISIBLE);

        int bgColor = Home.ACCENT;
        try { bgColor = Color.parseColor(ann.color); } catch (Throwable ignored) { }

        LinearLayout bar = new LinearLayout(home);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(home.u(14, 12), home.u(10, 8), home.u(14, 12), home.u(10, 8));
        bar.setBackground(Home.rounded(bgColor, home.dp(12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = home.dp(8);
        lp.bottomMargin = home.dp(4);

        TextView msg = home.text(ann.text, home.sp(14, 13), Color.WHITE, true);
        msg.setMaxLines(3);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(msg, new LinearLayout.LayoutParams(0, -2, 1));

        if (!ann.url.isEmpty() && ann.url.startsWith("http")) {
            TextView open = home.text("Open \u25B6", home.sp(12, 11), Color.WHITE, true);
            open.setPadding(home.dp(10), home.dp(4), home.dp(10), home.dp(4));
            open.setBackground(Home.rounded(0x33000000, home.dp(8)));
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-2, -2);
            olp.leftMargin = home.dp(10);
            bar.addView(open, olp);
            home.focusable(bar, home.dp(12));
            bar.setOnClickListener(v -> home.openLink(ann.url));
        }

        slot.addView(bar, lp);
    }

    /** Returns recent Admin Panel broadcasts (last 7 days) so they also show in Settings -> Notifications. */
    static List<Msg> recent() {
        List<Msg> out = new ArrayList<>();
        long cutoff = System.currentTimeMillis() - 7L * 24L * 3600_000L;
        try {
            JSONArray a = new JSONArray(App.prefs.getString(PREF_HISTORY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Msg m = parseOne(o, o.optLong("id", 0L));
                if (m != null && matchesPlatform(m.target) && (m.time <= 0L || m.time >= cutoff)) out.add(m);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private static boolean matchesPlatform(String target) {
        if (target == null || target.isEmpty() || "all".equalsIgnoreCase(target)) return true;
        if ("tv".equalsIgnoreCase(target)) return App.tv;
        if ("mobile".equalsIgnoreCase(target)) return !App.tv;
        return true;
    }

    private static void postSystemNotification(Context ctx, Msg m) {
        if (App.tv) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "HANNUTV Updates & Alerts", NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            Intent click = !m.url.isEmpty() && m.url.startsWith("http")
                ? new Intent(Intent.ACTION_VIEW, Uri.parse(m.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                : new Intent(ctx, Home.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(ctx, (int) (m.id & 0x7FFFFFFF), click, flags);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_logo)
                .setContentTitle(m.title.isEmpty() ? "HANNUTV" : m.title)
                .setContentText(m.body)
                .setStyle(new Notification.BigTextStyle().bigText(m.body))
                .setAutoCancel(true)
                .setContentIntent(pi);
            nm.notify((int) (m.id & 0x7FFFFFFF), b.build());
        } catch (Throwable ignored) { }
    }

    private static void showInAppPopup(Activity a, Msg m) {
        if (a == null || a.isFinishing() || a.isDestroyed() || popupShowing) return;
        popupShowing = true;

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Home.dp(a, 22);
        box.setPadding(p, p, p, Home.dp(a, 16));

        ImageView logo = new ImageView(a);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Home.dp(a, 58), Home.dp(a, 58));
        lp.bottomMargin = Home.dp(a, 12);
        box.addView(logo, lp);

        TextView head = new TextView(a);
        head.setText(m.title.isEmpty() ? "HANNUTV Message" : m.title);
        head.setTextColor(Home.TEXT);
        head.setTextSize(19);
        head.setTypeface(null, Typeface.BOLD);
        head.setGravity(Gravity.CENTER);
        box.addView(head);

        if (!m.body.isEmpty()) {
            TextView body = new TextView(a);
            body.setText(m.body);
            body.setTextColor(Home.MUTED);
            body.setTextSize(14);
            body.setGravity(Gravity.CENTER);
            body.setPadding(0, Home.dp(a, 10), 0, Home.dp(a, 18));
            box.addView(body);
        }

        LinearLayout btns = new LinearLayout(a);
        btns.setGravity(Gravity.CENTER);

        TextView openBtn = null;
        if (!m.url.isEmpty() && m.url.startsWith("http")) {
            openBtn = new TextView(a);
            openBtn.setText(m.buttonText.isEmpty() ? "Open Now" : m.buttonText);
            openBtn.setTextColor(Color.WHITE);
            openBtn.setTextSize(14);
            openBtn.setTypeface(null, Typeface.BOLD);
            openBtn.setPadding(Home.dp(a, 22), Home.dp(a, 10), Home.dp(a, 22), Home.dp(a, 10));
            openBtn.setBackground(Home.rounded(Home.ACCENT, Home.dp(a, 22)));
            openBtn.setFocusable(true);
            btns.addView(openBtn);
        }

        TextView okBtn = new TextView(a);
        okBtn.setText("OK");
        okBtn.setTextColor(openBtn == null ? Color.WHITE : Home.MUTED);
        okBtn.setTextSize(14);
        okBtn.setTypeface(null, Typeface.BOLD);
        okBtn.setPadding(Home.dp(a, 24), Home.dp(a, 10), Home.dp(a, 24), Home.dp(a, 10));
        if (openBtn == null) okBtn.setBackground(Home.rounded(Home.ACCENT, Home.dp(a, 22)));
        okBtn.setFocusable(true);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-2, -2);
        if (openBtn != null) olp.leftMargin = Home.dp(a, 10);
        btns.addView(okBtn, olp);
        box.addView(btns);

        AlertDialog dlg = new AlertDialog.Builder(a).setView(box).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawable(Home.rounded(Home.CARD, Home.dp(a, 18)));
        dlg.setOnDismissListener(d -> popupShowing = false);
        okBtn.setOnClickListener(v -> dlg.dismiss());
        if (openBtn != null) {
            openBtn.setOnClickListener(v -> {
                dlg.dismiss();
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(m.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable ignored) { }
            });
        }
        dlg.show();
        (openBtn != null ? openBtn : okBtn).requestFocus();
    }

    private static List<Msg> parseBroadcasts(String raw) {
        List<Msg> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(raw);
            for (Iterator<String> it = root.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject o = root.optJSONObject(k);
                if (o == null) continue;
                long fallbackId = 0L;
                try { fallbackId = Long.parseLong(k.replaceAll("[^0-9]", "")); } catch (Exception ignored) { }
                Msg m = parseOne(o, fallbackId);
                if (m != null) out.add(m);
            }
            Collections.sort(out, (a, b) -> Long.compare(b.time, a.time));
        } catch (Throwable ignored) { }
        return out;
    }

    private static Msg parseOne(JSONObject o, long fallbackId) {
        String title = o.optString("title", "").trim();
        String body = o.optString("body", o.optString("message", "")).trim();
        if (title.isEmpty() && body.isEmpty()) return null;
        Msg m = new Msg();
        m.id = o.optLong("id", fallbackId);
        m.time = o.optLong("time", m.id);
        if (m.id <= 0L) m.id = m.time;
        m.title = title;
        m.body = body;
        m.target = o.optString("target", "all").trim().toLowerCase(Locale.ROOT);
        m.url = o.optString("url", "").trim();
        m.buttonText = o.optString("buttonText", "").trim();
        return m;
    }

    private static void saveHistory(List<Msg> list) {
        try {
            JSONArray a = new JSONArray();
            int n = Math.min(20, list.size());
            for (int i = 0; i < n; i++) {
                Msg m = list.get(i);
                a.put(new JSONObject()
                    .put("id", m.id)
                    .put("time", m.time)
                    .put("title", m.title)
                    .put("body", m.body)
                    .put("target", m.target)
                    .put("url", m.url)
                    .put("buttonText", m.buttonText));
            }
            App.prefs.edit().putString(PREF_HISTORY, a.toString()).apply();
        } catch (Throwable ignored) { }
    }

    private static Announcement parseAnnouncement(String raw) {
        if (raw == null || !raw.trim().startsWith("{")) return null;
        try {
            JSONObject o = new JSONObject(raw);
            Announcement a = new Announcement();
            a.enabled = o.optBoolean("enabled", false);
            a.text = o.optString("text", "").trim();
            a.url = o.optString("url", "").trim();
            a.color = o.optString("color", "#FF3B5C").trim();
            return a;
        } catch (Throwable ignored) {
            return null;
        }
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
