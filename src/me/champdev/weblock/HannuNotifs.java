package me.champdev.weblock;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * HANNUTV notifications. Two places show what Firebase sent:
 *  - the bell in Settings (kept for 24 hours, then gone), and
 *  - the phone's own notification bar (show()).
 * Storage is its own small prefs file, so it works from the Firebase service even before the app's screens exist.
 */
public final class HannuNotifs {
    public static final String CHANNEL = "hannutv_updates";   // the same id goes in AndroidManifest (default_notification_channel_id)
    static final String PREFS = "hannutv_notifs", LIST = "list", SEEN = "seen";
    static final String LOCAL = "hannutv_local";               // tag of the notifications this class posts itself
    static final String FCM_TAG = "FCM-Notification";          // tag Firebase gives the notifications it shows by itself (app in background)
    static final long DAY = 24L * 60 * 60 * 1000;
    static final int MAX = 50;

    public static final class Item {
        public final String id, title, body;
        public final long time;

        Item(String id, String title, String body, long time) {
            this.id = id;
            this.title = title;
            this.body = body;
            this.time = time;
        }
    }

    private HannuNotifs() { }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- the 24 hour list ----

    /** Everything from the last 24 hours, newest first. Older entries are removed from storage here. */
    public static synchronized List<Item> recent(Context c) {
        List<Item> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        boolean dropped = false;
        try {
            JSONArray a = new JSONArray(prefs(c).getString(LIST, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                long t = o.optLong("t");
                if (now - t > DAY) { dropped = true; continue; }
                out.add(new Item(o.optString("id"), o.optString("title"), o.optString("body"), t));
            }
        } catch (Exception e) {
            dropped = true;   // unreadable: start clean
        }
        Collections.sort(out, (x, y) -> Long.compare(y.time, x.time));
        if (dropped) write(c, out);
        return out;
    }

    /** Adds one. The same id (or the same words within a minute) is only kept once. */
    public static synchronized void save(Context c, String id, String title, String body, long time) {
        if (title == null) title = "";
        if (body == null) body = "";
        List<Item> list = recent(c);
        for (Item n : list)
            if (n.id.equals(id) || (n.title.equals(title) && n.body.equals(body) && Math.abs(n.time - time) < 60000)) return;
        list.add(0, new Item(id, title, body, time));
        Collections.sort(list, (x, y) -> Long.compare(y.time, x.time));
        while (list.size() > MAX) list.remove(list.size() - 1);
        write(c, list);
    }

    private static void write(Context c, List<Item> list) {
        try {
            JSONArray a = new JSONArray();
            for (Item n : list) a.put(new JSONObject().put("id", n.id).put("title", n.title).put("body", n.body).put("t", n.time));
            prefs(c).edit().putString(LIST, a.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** How many arrived since the bell was last opened (the red number). */
    public static int unread(Context c) {
        long seen = prefs(c).getLong(SEEN, 0);
        int n = 0;
        for (Item i : recent(c)) if (i.time > seen) n++;
        return n;
    }

    public static void markSeen(Context c) {
        prefs(c).edit().putLong(SEEN, System.currentTimeMillis()).apply();
    }

    // ---- the phone's notification bar ----

    public static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "HANNUTV", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("News and updates from HANNUTV");
        nm.createNotificationChannel(ch);
    }

    /** Posts it in the notification bar. Tapping opens the app. (Android 13+ without the permission: nothing shows, nothing breaks.) */
    public static void show(Context c, String title, String body, String id) {
        try {
            ensureChannel(c);
            Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (open == null) open = new Intent(c, Home.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent tap = PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
            b.setSmallIcon(R.drawable.ic_stat_hannutv)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setColor(0xFFFF3B5C)
                .setAutoCancel(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setContentIntent(tap);
            if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(LOCAL, id.hashCode(), b.build());
        } catch (Exception ignored) { }
    }

    // ---- messages that Firebase showed by itself (app closed or in the background) ----

    /**
     * Firebase shows a "notification" message by itself while the app is in the background, and the app's code does not run for it.
     * So when the app opens, the ones still in the notification bar are added to the list (best effort, Android 6+).
     */
    public static void importTray(Context c) {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            long now = System.currentTimeMillis();
            for (StatusBarNotification s : nm.getActiveNotifications()) {
                String tag = s.getTag();
                if (!c.getPackageName().equals(s.getPackageName()) || tag == null || !tag.startsWith(FCM_TAG)) continue;
                if (s.getNotification() == null || s.getNotification().extras == null || now - s.getPostTime() > DAY) continue;
                Bundle e = s.getNotification().extras;
                CharSequence t = e.getCharSequence(Notification.EXTRA_TITLE), b = e.getCharSequence(Notification.EXTRA_TEXT);
                String title = t == null ? "" : t.toString(), body = b == null ? "" : b.toString();
                if (title.isEmpty() && body.isEmpty()) continue;
                save(c, "tray:" + s.getPostTime() + ":" + tag, title.isEmpty() ? "HANNUTV" : title, body, s.getPostTime());
            }
        } catch (Exception ignored) { }
    }

    /**
     * A tap on a notification Firebase showed by itself opens the app with the message's custom data as extras.
     * If the message carried "title" and "body" there (Firebase console: Additional options > Custom data), they go in the list.
     */
    public static void fromIntent(Context c, Intent i) {
        if (i == null) return;
        Bundle e = i.getExtras();
        if (e == null || !(e.containsKey("google.message_id") || e.containsKey("google.sent_time") || e.containsKey("from"))) return;
        String title = e.getString("title"), body = e.getString("body");
        if ((title == null || title.isEmpty()) && (body == null || body.isEmpty())) return;
        String id = e.containsKey("google.message_id") ? "msg:" + e.getString("google.message_id") : "open:" + String.valueOf(e.get("google.sent_time"));
        save(c, id, title == null || title.isEmpty() ? "HANNUTV" : title, body, System.currentTimeMillis());
    }
}
