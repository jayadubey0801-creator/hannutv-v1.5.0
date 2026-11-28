package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.function.Consumer;

/** Checks Firebase Realtime Database for a HANNUTV update and sends users directly to the HANNUTV website. */
final class Update {
    static final String FIREBASE_URL = "https://hannutv-54545-default-rtdb.firebaseio.com/update.json";
    static final String WEBSITE_URL = "https://YOUR-HANNUTV-WEBSITE.com";   // <-- Yahan apni HANNUTV website ka link daalo
    static final long EVERY = 3600L * 1000;
    static final int HOURLY = 7001, AT_BOOT = 7002;
    private static volatile boolean busy;
    private static volatile boolean shownInSession;

    static String installed() {
        try { return App.app.getPackageManager().getPackageInfo(App.app.getPackageName(), 0).versionName; } catch (Exception e) { return "0"; }
    }

    @SuppressWarnings("deprecation")
    static int installedCode() {
        try { return App.app.getPackageManager().getPackageInfo(App.app.getPackageName(), 0).versionCode; } catch (Exception e) { return 0; }
    }

    static boolean auto() {
        return App.prefs.getBoolean("updateCheck", true);
    }

    static void schedule(Context c, boolean boot) {
        try {
            JobScheduler js = c.getSystemService(JobScheduler.class);
            ComponentName cn = new ComponentName(c, Job.class);
            if (js.getPendingJob(HOURLY) == null)
                js.schedule(new JobInfo.Builder(HOURLY, cn).setPeriodic(EVERY).setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
            if (boot) js.schedule(new JobInfo.Builder(AT_BOOT, cn).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
        } catch (RuntimeException ignored) { }
    }

    public static class Job extends JobService {
        @Override public boolean onStartJob(JobParameters p) {
            if (!auto()) return false;
            App.io.execute(() -> { check(); jobFinished(p, false); });
            return true;
        }

        @Override public boolean onStopJob(JobParameters p) { return false; }
    }

    static boolean due() {
        return auto() && !busy;
    }

    /** Fetches update.json from Firebase Realtime Database. */
    static boolean check() {
        busy = true;
        try {
            String raw = Iptv.download(FIREBASE_URL);
            if (raw == null || !raw.trim().startsWith("{")) return false;
            JSONObject o = new JSONObject(raw);
            String ver = o.optString("version", o.optString("versionName", "")).trim();
            int code = o.optInt("versionCode", 0);
            String title = o.optString("title", "HANNUTV Update Available").trim();
            String msg = o.optString("message", o.optString("notes", "Naya update aa gaya hai! Website se latest version download karein.")).trim();
            String url = o.optString("url", WEBSITE_URL).trim();
            if (url.isEmpty()) url = WEBSITE_URL;
            boolean force = o.optBoolean("force", false);

            App.prefs.edit()
                .putString("updateVer", ver)
                .putInt("updateCode", code)
                .putString("updateTitle", title)
                .putString("updateNotes", msg)
                .putString("updateUrl", url)
                .putBoolean("updateForce", force)
                .putLong("updateAt", System.currentTimeMillis())
                .apply();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            busy = false;
        }
    }

    /** Checks Firebase on startup and shows the update popup immediately when a newer release is live. */
    static void checkAndShow(Activity a) {
        if (shownInSession) return;
        App.io.execute(() -> {
            if (!check()) return;
            String ver = App.prefs.getString("updateVer", "");
            int code = App.prefs.getInt("updateCode", 0);
            boolean hasNew = (code > 0 && code > installedCode()) || (!ver.isEmpty() && newer(ver, installed()));
            if (!hasNew) return;
            String title = App.prefs.getString("updateTitle", "HANNUTV Update Available");
            String msg = App.prefs.getString("updateNotes", "Naya update aa gaya hai! Website se download karein.");
            String url = App.prefs.getString("updateUrl", WEBSITE_URL);
            boolean force = App.prefs.getBoolean("updateForce", false);
            if (!force && !ver.isEmpty() && ver.equals(App.prefs.getString("updateSkip", ""))) return;

            shownInSession = true;
            App.main.post(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                showDialog(a, title, ver, msg, url, force);
            });
        });
    }

    static void showDialog(Activity a, String title, String ver, String msg, String url, boolean force) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Home.dp(a, 22);
        box.setPadding(p, p, p, Home.dp(a, 14));

        ImageView logo = new ImageView(a);
        logo.setImageResource(R.drawable.ic_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Home.dp(a, 64), Home.dp(a, 64));
        lp.bottomMargin = Home.dp(a, 12);
        box.addView(logo, lp);

        TextView head = new TextView(a);
        head.setText(ver.isEmpty() ? title : title + " (v" + ver + ")");
        head.setTextColor(Home.TEXT);
        head.setTextSize(19);
        head.setTypeface(null, android.graphics.Typeface.BOLD);
        head.setGravity(Gravity.CENTER);
        box.addView(head);

        TextView body = new TextView(a);
        body.setText(msg);
        body.setTextColor(Home.MUTED);
        body.setTextSize(14);
        body.setGravity(Gravity.CENTER);
        body.setPadding(0, Home.dp(a, 10), 0, Home.dp(a, 18));
        box.addView(body);

        LinearLayout btns = new LinearLayout(a);
        btns.setGravity(Gravity.CENTER);

        TextView updateBtn = new TextView(a);
        updateBtn.setText("Update Now");
        updateBtn.setTextColor(Color.WHITE);
        updateBtn.setTextSize(15);
        updateBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        updateBtn.setPadding(Home.dp(a, 22), Home.dp(a, 11), Home.dp(a, 22), Home.dp(a, 11));
        updateBtn.setBackground(Home.rounded(Home.ACCENT, Home.dp(a, 22)));
        updateBtn.setFocusable(true);
        btns.addView(updateBtn);

        TextView laterBtn = null;
        if (!force) {
            laterBtn = new TextView(a);
            laterBtn.setText("Later");
            laterBtn.setTextColor(Home.MUTED);
            laterBtn.setTextSize(14);
            laterBtn.setPadding(Home.dp(a, 18), Home.dp(a, 11), Home.dp(a, 18), Home.dp(a, 11));
            laterBtn.setFocusable(true);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
            llp.leftMargin = Home.dp(a, 10);
            btns.addView(laterBtn, llp);
        }
        box.addView(btns);

        AlertDialog dlg = new AlertDialog.Builder(a).setView(box).setCancelable(!force).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawable(Home.rounded(Home.CARD, Home.dp(a, 18)));
        updateBtn.setOnClickListener(v -> {
            openWebsite(a, url);
            if (!force) dlg.dismiss();
        });
        if (laterBtn != null) {
            laterBtn.setOnClickListener(v -> {
                if (!ver.isEmpty()) skip(ver);
                dlg.dismiss();
            });
        }
        dlg.show();
        updateBtn.requestFocus();
    }

    static void openWebsite(Context c, String url) {
        String target = (url == null || url.trim().isEmpty()) ? WEBSITE_URL : url.trim();
        if (!target.matches("(?i)^https?://.*")) target = "https://" + target;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
            if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception ignored) { }
    }

    static String latest() {
        String v = App.prefs.getString("updateVer", "");
        int code = App.prefs.getInt("updateCode", 0);
        return (code > installedCode() || newer(v, installed())) ? v : "";
    }

    static String available() {
        String v = latest();
        boolean force = App.prefs.getBoolean("updateForce", false);
        return (!force && v.equals(App.prefs.getString("updateSkip", ""))) ? "" : v;
    }

    static String notes() {
        return plain(App.prefs.getString("updateNotes", ""));
    }

    static String plain(String md) {
        return md.replaceAll("(?m)^#{1,6}\\s*", "").replaceAll("(?m)^\\s*[-*] ", "\u2022 ").replace("**", "").replace("`", "").trim();
    }

    static void skip(String version) {
        App.prefs.edit().putString("updateSkip", version).apply();
    }

    static boolean newer(String a, String b) {
        int[] x = nums(a), y = nums(b);
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return x[i] > y[i];
        return false;
    }

    private static int[] nums(String v) {
        int[] n = new int[3];
        String[] p = v.replaceFirst("^\\D+", "").split("\\D+");
        for (int i = 0; i < 3 && i < p.length; i++) {
            try { n[i] = Integer.parseInt(p[i]); } catch (NumberFormatException ignored) { }
        }
        return n;
    }

    static void install(Consumer<String> status) {
        openWebsite(App.app, App.prefs.getString("updateUrl", WEBSITE_URL));
        if (status != null) App.main.post(() -> status.accept("Opening website..."));
    }
}