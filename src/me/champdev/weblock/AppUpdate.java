package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;

import org.json.JSONObject;

final class AppUpdate {
    static final String UPDATE_JSON = "https://raw.githubusercontent.com/jayadubey0801-creator/hannutv-v1.5.0/main/update.json";
    private static boolean checked;

    static void check(Activity a) {
        if (checked) return;
        checked = true;
        App.io.execute(() -> {
            try {
                String raw = Iptv.download(UPDATE_JSON);
                JSONObject o = new JSONObject(raw);
                int latest = o.optInt("versionCode", 0);
                String name = o.optString("versionName", "");
                String apkUrl = o.optString("apkUrl", "").trim();
                String notes = o.optString("notes", "Bug fixes and improvements.");
                boolean force = o.optBoolean("force", false);

                @SuppressWarnings("deprecation")
                int current = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionCode;
                if (latest <= current || apkUrl.isEmpty()) return;

                App.main.post(() -> {
                    if (a.isFinishing() || a.isDestroyed()) return;
                    AlertDialog.Builder b = new AlertDialog.Builder(a)
                        .setTitle("HANNUTV Update " + name)
                        .setMessage(notes)
                        .setCancelable(!force)
                        .setPositiveButton("Update Now", (d, w) -> {
                            try {
                                a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)));
                            } catch (Exception ignored) { }
                            if (force) a.finish();
                        });
                    if (!force) b.setNegativeButton("Later", null);
                    b.show();
                });
            } catch (Exception ignored) { }
        });
    }
}