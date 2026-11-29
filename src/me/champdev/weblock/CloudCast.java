package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Cloud Remote Cast for HANNUTV:
 * - First time a phone casts to a HANNUTV TV on local Wi-Fi, that TV is automatically saved & paired.
 * - Thereafter, the phone can cast & control that saved TV from ANY network — Mobile Data (4G/5G),
 *   a different Wi-Fi, or from anywhere in the world (e.g. USA -> home Wi-Fi TV in India) via Firebase RTDB.
 * - Uses direct HTTP (Proxy.NO_PROXY) on its own thread so WARP or busy catalogs never delay commands.
 */
final class CloudCast {
    private static final String TAG = "CloudCast";
    private static final String DB_BASE = "https://hannutv-54545-default-rtdb.firebaseio.com/cloudcast";
    private static final String PREF_TV_ID = "cloudTvId";
    private static final String PREF_SAVED_TVS = "cloudSavedTvs";
    private static final String PREF_LAST_CMD = "cloudLastCmdId";
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

    private static final ExecutorService net = Executors.newCachedThreadPool();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private static volatile boolean tvLoopStarted;
    private static volatile long lastHandledCmdId;

    // Active Cloud Cast session on phone
    static volatile String activeTvId;
    static volatile String activeTvName;
    static volatile long activeLastPos;

    static final class SavedTv {
        final String tvId;
        final String name;
        final String hostPort;
        SavedTv(String tvId, String name, String hostPort) {
            this.tvId = tvId;
            this.name = name;
            this.hostPort = hostPort == null ? "" : hostPort;
        }
    }

    /** Permanent 6-character Cloud TV Code for this TV device. */
    static String tvId() {
        String id = App.prefs.getString(PREF_TV_ID, "");
        if (id != null && id.length() >= 6) return id;
        SecureRandom rng = new SecureRandom();
        StringBuilder sb = new StringBuilder(6);
        for (int i = 0; i < 6; i++) sb.append(ALPHABET.charAt(rng.nextInt(ALPHABET.length())));
        id = sb.toString();
        App.prefs.edit().putString(PREF_TV_ID, id).apply();
        return id;
    }

    private static String safeKey(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "tv";
        String s = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
        s = s.replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "tv" : s;
    }

    private static String localIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        if (ip != null && !ip.startsWith("169.254.")) return ip;
                    }
                }
            }
        } catch (Throwable ignored) { }
        return "";
    }

    // ==================== HTTP HELPERS (DIRECT, NO WARP) ====================

    private static String httpGet(String path) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(DB_BASE + path).openConnection(Proxy.NO_PROXY);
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

    /** Returns HTTP status code (200 = ok, 401/403 = Firebase rules denied, -1 = network error). */
    private static int httpPut(String path, JSONObject body) {
        HttpURLConnection c = null;
        try {
            byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
            c = (HttpURLConnection) new URL(DB_BASE + path).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(7000);
            c.setReadTimeout(9000);
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(data);
            }
            return c.getResponseCode();
        } catch (Throwable e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ==================== TV SIDE: PRESENCE + COMMAND LISTENER ====================

    static void startTv(Context ctx) {
        if (!App.tv || tvLoopStarted) return;
        tvLoopStarted = true;
        lastHandledCmdId = App.prefs.getLong(PREF_LAST_CMD, 0L);

        Thread t = new Thread(() -> {
            final String id = tvId();
            long lastBeat = 0;
            long lastStatus = 0;

            while (true) {
                try {
                    long now = System.currentTimeMillis();
                    // 1. Heartbeat & LAN directory registration every 25s
                    if (now - lastBeat >= 25000L) {
                        lastBeat = now;
                        registerTvPresence(ctx, id, now);
                    }

                    // 2. Poll cloud command for this TV every 2s
                    String raw = httpGet("/tvs/" + id + "/cmd.json");
                    if (raw != null && raw.trim().startsWith("{")) {
                        JSONObject cmd = new JSONObject(raw);
                        long cmdId = cmd.optLong("id", 0L);
                        long sentAt = cmd.optLong("sentAt", 0L);
                        if (cmdId > lastHandledCmdId && (sentAt == 0L || Math.abs(now - sentAt) < 180000L)) {
                            lastHandledCmdId = cmdId;
                            App.prefs.edit().putLong(PREF_LAST_CMD, cmdId).apply();
                            main.post(() -> handleTvCommand(ctx, id, cmd));
                        }
                    }

                    // 3. Push live player status back to cloud every 3s while playing
                    if (PlayerActivity.current != null && now - lastStatus >= 3000L) {
                        lastStatus = now;
                        pushTvStatus(id);
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "TV poll loop warning: " + e.getMessage());
                }

                try { Thread.sleep(2000L); } catch (InterruptedException ignored) { break; }
            }
        }, "cloudcast-tv");
        t.setDaemon(true);
        t.start();
    }

    /** Immediately pushes TV info to Firebase (called when TV opens its QR Code dialog). */
    static void forceRegisterTvNow(Context ctx) {
        if (!App.tv || ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        net.execute(() -> registerTvPresence(appCtx, tvId(), System.currentTimeMillis()));
    }

    /** Verifies a scanned/entered Cloud TV Code against Firebase and saves it permanently on the phone. */
    static void verifyAndSaveCode(Activity a, String rawCode, String fallbackName, Runnable onSaved) {
        verifyAndSaveCode(a, rawCode, fallbackName, tv -> { if (onSaved != null) onSaved.run(); });
    }

    /** Verifies a scanned/entered Cloud TV Code, saves permanently, and delivers the SavedTv (e.g. for instant cast). */
    static void verifyAndSaveCode(Activity a, String rawCode, String fallbackName, Consumer<SavedTv> onSavedTv) {
        if (a == null || a.isFinishing()) return;
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (code.length() < 4) {
            Toast.makeText(a, "Please enter a valid TV Code", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(a, "Linking TV " + code + "...", Toast.LENGTH_SHORT).show();
        net.execute(() -> {
            String raw = httpGet("/tvs/" + code + "/info.json");
            String name = null;
            if (raw != null && raw.trim().startsWith("{")) {
                try { name = new JSONObject(raw).optString("name", fallbackName); } catch (Throwable ignored) { }
            }
            final String finalName = (name != null && !name.trim().isEmpty()) ? name.trim()
                : (fallbackName != null && !fallbackName.trim().isEmpty() ? fallbackName.trim() : "HANNUTV");
            saveTv(code, finalName, "");
            SavedTv savedTv = new SavedTv(code, finalName, "");
            main.post(() -> {
                if (a.isFinishing()) return;
                Toast.makeText(a, "Connected & Saved " + finalName + " (" + code + ") permanently!", Toast.LENGTH_SHORT).show();
                if (onSavedTv != null) onSavedTv.accept(savedTv);
            });
        });
    }

    private static void registerTvPresence(Context ctx, String id, long now) {
        try {
            String name = "HANNUTV";
            try {
                String n = Cast.tvName(ctx);
                if (n != null && !n.trim().isEmpty()) name = n.trim();
            } catch (Throwable ignored) { }
            String ip = localIpv4();

            JSONObject info = new JSONObject()
                .put("tvId", id)
                .put("name", name)
                .put("ip", ip)
                .put("onlineAt", now);

            httpPut("/tvs/" + id + "/info.json", info);
            if (!ip.isEmpty()) {
                httpPut("/lan/" + safeKey(name) + "_" + safeKey(ip) + ".json", info);
            }
            httpPut("/names/" + safeKey(name) + ".json", info);
        } catch (Throwable ignored) { }
    }

    private static void pushTvStatus(String id) {
        main.post(() -> {
            PlayerActivity p = PlayerActivity.current;
            if (p == null || p.player == null) return;
            try {
                boolean playing = p.player.isPlaying();
                long pos = Math.max(0L, p.player.getCurrentPosition());
                long dur = Math.max(0L, p.player.getDuration());
                String t = p.title != null ? String.valueOf(p.title.getText()) : "";
                JSONObject st = new JSONObject()
                    .put("playing", playing)
                    .put("pos", pos)
                    .put("dur", dur)
                    .put("title", t)
                    .put("updatedAt", System.currentTimeMillis());
                net.execute(() -> httpPut("/tvs/" + id + "/status.json", st));
            } catch (Throwable ignored) { }
        });
    }

    private static void handleTvCommand(Context ctx, String id, JSONObject cmd) {
        String action = cmd.optString("action", "");
        Log.i(TAG, "CloudCast TV command: " + action);

        switch (action) {
            case "play":
                launchOnTv(ctx, id, cmd);
                break;
            case "pause":
                if (PlayerActivity.current != null && PlayerActivity.current.player != null) {
                    PlayerActivity.current.player.pause();
                    pushTvStatus(id);
                }
                break;
            case "resume":
                if (PlayerActivity.current != null && PlayerActivity.current.player != null) {
                    PlayerActivity.current.player.play();
                    pushTvStatus(id);
                }
                break;
            case "seek":
                if (PlayerActivity.current != null && PlayerActivity.current.player != null) {
                    long cur = Math.max(0L, PlayerActivity.current.player.getCurrentPosition());
                    long dur = PlayerActivity.current.player.getDuration();
                    long target = cmd.has("delta") ? (cur + cmd.optLong("delta", 0L)) : cmd.optLong("pos", cur);
                    if (target < 0L) target = 0L;
                    if (dur > 0L && target > dur) target = dur;
                    PlayerActivity.current.player.seekTo(target);
                    pushTvStatus(id);
                }
                break;
            case "setAudio":
                if (PlayerActivity.current != null) {
                    PlayerActivity.current.applyCastAudioTrack(
                        cmd.optInt("audioIndex", -1),
                        cmd.optString("audioLang", ""),
                        cmd.optString("audioLabel", ""),
                        cmd.optString("audioId", "")
                    );
                }
                break;
            case "stop":
                if (PlayerActivity.current != null) {
                    PlayerActivity.current.finish();
                }
                net.execute(() -> {
                    try {
                        httpPut("/tvs/" + id + "/status.json", new JSONObject()
                            .put("playing", false).put("stopped", true).put("updatedAt", System.currentTimeMillis()));
                    } catch (Throwable ignored) { }
                });
                break;
            default:
                break;
        }
    }

    private static void launchOnTv(Context ctx, String id, JSONObject cmd) {
        String url = cmd.optString("url", "");
        String m3u8Text = cmd.optString("m3u8Text", "");
        if ((url.isEmpty() || url.startsWith("file://")) && !m3u8Text.isEmpty()) {
            try {
                java.io.File f = new java.io.File(ctx.getApplicationContext().getCacheDir(), "cast_stream_" + System.currentTimeMillis() + ".m3u8");
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                    fos.write(m3u8Text.getBytes(StandardCharsets.UTF_8));
                }
                url = android.net.Uri.fromFile(f).toString();
            } catch (Throwable t) {
                Log.w(TAG, "Failed to materialize cast m3u8Text: " + t.getMessage());
            }
        }
        if (url.isEmpty() || url.startsWith("file:///data/user/0/") && !new java.io.File(android.net.Uri.parse(url).getPath()).exists()) {
            Toast.makeText(ctx.getApplicationContext(), "Stream link unavailable on TV — retry from phone", Toast.LENGTH_LONG).show();
            return;
        }

        try {
            Intent in = new Intent(ctx.getApplicationContext(), PlayerActivity.class);
            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            in.putExtra("directCast", true);
            in.putExtra("usePreload", false);
            in.putExtra("serverFailed", false);
            in.putExtra("url", url);
            in.putExtra("dash", cmd.optBoolean("dash", false));
            if (!cmd.optString("streamMime", "").isEmpty()) in.putExtra("streamMime", cmd.optString("streamMime"));
            in.putExtra("headers", cmd.optString("headers", "{}"));
            in.putExtra("title", cmd.optString("title", "HANNUTV"));

            ArrayList<String> subs = new ArrayList<>();
            JSONArray sa = cmd.optJSONArray("subs");
            if (sa != null) {
                for (int i = 0; i < sa.length(); i++) {
                    String s = sa.optString(i, "");
                    if (!s.isEmpty()) subs.add(s);
                }
            }
            in.putStringArrayListExtra("subs", subs);

            long pos = cmd.optLong("pos", 0L);
            if (pos > 0L) in.putExtra("castAt", pos);

            // Exact audio language / track selected on mobile!
            if (cmd.has("audioIndex")) in.putExtra("castAudioIndex", cmd.optInt("audioIndex", -1));
            if (!cmd.optString("audioLang", "").isEmpty()) in.putExtra("castAudioLang", cmd.optString("audioLang"));
            if (!cmd.optString("audioLabel", "").isEmpty()) in.putExtra("castAudioLabel", cmd.optString("audioLabel"));
            if (!cmd.optString("audioId", "").isEmpty()) in.putExtra("castAudioId", cmd.optString("audioId"));
            if (cmd.has("viaWarp")) in.putExtra("castViaWarp", cmd.optBoolean("viaWarp", false) ? 1 : 0);

            if (!cmd.optString("ghostServer", "").isEmpty()) in.putExtra("ghostServer", cmd.optString("ghostServer"));
            if (!cmd.optString("tmdb", "").isEmpty()) in.putExtra("tmdb", cmd.optString("tmdb"));
            if (!cmd.optString("mime", "").isEmpty()) in.putExtra("mime", cmd.optString("mime"));
            if (!cmd.optString("channel", "").isEmpty()) in.putExtra("channel", cmd.optString("channel"));
            if (!cmd.optString("imdb", "").isEmpty()) in.putExtra("imdb", cmd.optString("imdb"));
            if (cmd.has("series")) in.putExtra("series", cmd.optBoolean("series", false));
            if (cmd.optInt("season", 0) > 0) in.putExtra("season", cmd.optInt("season", 0));
            if (cmd.optInt("episode", 0) > 0) in.putExtra("episode", cmd.optInt("episode", 0));
            if (!cmd.optString("pageTitle", "").isEmpty()) in.putExtra("pageTitle", cmd.optString("pageTitle"));
            if (!cmd.optString("pageUrl", "").isEmpty()) in.putExtra("pageUrl", cmd.optString("pageUrl"));
            if (!cmd.optString("site", "").isEmpty()) in.putExtra("site", cmd.optString("site"));
            if (!cmd.optString("siteUrl", "").isEmpty()) in.putExtra("siteUrl", cmd.optString("siteUrl"));
            if (!cmd.optString("image", "").isEmpty()) in.putExtra("image", cmd.optString("image"));

            ctx.getApplicationContext().startActivity(in);
            String audLbl = cmd.optString("audioLabel", "");
            String toastMsg = "Playing from phone: " + cmd.optString("title", "HANNUTV")
                + (audLbl.isEmpty() ? "" : (" (" + audLbl + ")"));
            Toast.makeText(ctx.getApplicationContext(), toastMsg, Toast.LENGTH_SHORT).show();

            net.execute(() -> {
                try {
                    httpPut("/tvs/" + id + "/status.json", new JSONObject()
                        .put("playing", true)
                        .put("pos", pos)
                        .put("dur", 0L)
                        .put("title", cmd.optString("title", "HANNUTV"))
                        .put("updatedAt", System.currentTimeMillis()));
                } catch (Throwable ignored) { }
            });
        } catch (Throwable t) {
            Log.e(TAG, "launchOnTv failed", t);
        }
    }

    // ==================== PHONE SIDE: SAVED TV STORAGE & PAIRING ====================

    static List<SavedTv> savedTvs() {
        List<SavedTv> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(App.prefs.getString(PREF_SAVED_TVS, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String id = o.optString("tvId", "").trim();
                String name = o.optString("name", "HANNUTV").trim();
                String hp = o.optString("hostPort", "").trim();
                if (!id.isEmpty()) out.add(new SavedTv(id, name, hp));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    static boolean hasSavedTv() {
        return !savedTvs().isEmpty();
    }

    static SavedTv findSavedByName(String name) {
        if (name == null) return null;
        for (SavedTv tv : savedTvs()) {
            if (tv.name.equalsIgnoreCase(name.trim())) return tv;
        }
        return null;
    }

    static void saveTv(String tvId, String name, String hostPort) {
        if (tvId == null || tvId.trim().isEmpty()) return;
        String cleanId = tvId.trim().toUpperCase(Locale.ROOT);
        String cleanName = (name == null || name.trim().isEmpty()) ? "HANNUTV" : name.trim();
        List<SavedTv> list = savedTvs();
        list.removeIf(x -> x.tvId.equalsIgnoreCase(cleanId));
        list.add(0, new SavedTv(cleanId, cleanName, hostPort));
        writeSavedTvs(list);
    }

    static void removeSavedTv(String tvId) {
        List<SavedTv> list = savedTvs();
        list.removeIf(x -> x.tvId.equalsIgnoreCase(tvId));
        writeSavedTvs(list);
    }

    private static void writeSavedTvs(List<SavedTv> list) {
        try {
            JSONArray a = new JSONArray();
            for (SavedTv tv : list) {
                a.put(new JSONObject().put("tvId", tv.tvId).put("name", tv.name).put("hostPort", tv.hostPort));
            }
            App.prefs.edit().putString(PREF_SAVED_TVS, a.toString()).apply();
        } catch (Throwable ignored) { }
    }

    /**
     * Automatically pairs & permanently saves a HANNUTV TV the very first time the phone connects on Wi-Fi.
     */
    static void autoPairFromLocal(Context ctx, String tvName, String hostPort) {
        if (App.tv || tvName == null) return;
        net.execute(() -> {
            String ip = "";
            if (hostPort != null && !hostPort.isEmpty()) {
                int colon = hostPort.lastIndexOf(':');
                ip = colon > 0 ? hostPort.substring(0, colon) : hostPort;
                ip = ip.replace("[", "").replace("]", "");
            }

            JSONObject found = null;
            for (int attempt = 0; attempt < 2 && found == null; attempt++) {
                if (attempt > 0) {
                    try { Thread.sleep(1500L); } catch (InterruptedException ignored) { }
                }
                String raw = !ip.isEmpty() ? httpGet("/lan/" + safeKey(tvName) + "_" + safeKey(ip) + ".json") : null;
                if (raw == null || !raw.trim().startsWith("{")) {
                    raw = httpGet("/names/" + safeKey(tvName) + ".json");
                }
                if (raw != null && raw.trim().startsWith("{")) {
                    try { found = new JSONObject(raw); } catch (Throwable ignored) { }
                }
            }

            if (found != null) {
                String id = found.optString("tvId", "").trim();
                String resolvedName = found.optString("name", tvName).trim();
                if (!id.isEmpty()) {
                    boolean already = false;
                    for (SavedTv s : savedTvs()) {
                        if (s.tvId.equalsIgnoreCase(id)) { already = true; break; }
                    }
                    saveTv(id, resolvedName, hostPort);
                    if (!already && ctx != null) {
                        main.post(() -> Toast.makeText(ctx.getApplicationContext(),
                            "Saved " + resolvedName + " for Cloud TV (works on Mobile Data & anywhere)", Toast.LENGTH_LONG).show());
                    }
                }
            }
        });
    }

    /** Manual remote pairing using the 6-character Cloud TV Code shown on the TV screen. */
    static void showPairByCodeDialog(Activity a, Runnable onSaved) {
        showPairByCodeDialog(a, tv -> { if (onSaved != null) onSaved.run(); });
    }

    static void showPairByCodeDialog(Activity a, Consumer<SavedTv> onSavedTv) {
        if (a == null || a.isFinishing()) return;
        EditText in = new EditText(a);
        in.setHint("Enter 6-character TV Code (e.g. H8K4M2)");
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        in.setTextColor(Home.TEXT);
        in.setHintTextColor(Home.MUTED);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Home.dp(a, 20);
        box.setPadding(pad, Home.dp(a, 10), pad, 0);
        TextView help = new TextView(a);
        help.setText("Open HANNUTV on your TV \u2192 Settings \u2192 Cloud TV Code to find your 6-character code.");
        help.setTextColor(Home.MUTED);
        help.setTextSize(13);
        help.setPadding(0, 0, 0, Home.dp(a, 10));
        box.addView(help);
        box.addView(in);

        new AlertDialog.Builder(a)
            .setTitle("Pair TV with Code")
            .setView(box)
            .setPositiveButton("Save TV", (d, w) -> {
                String code = in.getText().toString().trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
                if (code.length() < 4) {
                    Toast.makeText(a, "Please enter a valid TV Code", Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(a, "Connecting to TV " + code + "...", Toast.LENGTH_SHORT).show();
                net.execute(() -> {
                    String raw = httpGet("/tvs/" + code + "/info.json");
                    String name = null;
                    if (raw != null && raw.trim().startsWith("{")) {
                        try { name = new JSONObject(raw).optString("name", "HANNUTV"); } catch (Throwable ignored) { }
                    }
                    final String tvName = name;
                    main.post(() -> {
                        if (a.isFinishing()) return;
                        if (tvName == null) {
                            Toast.makeText(a, "TV Code not found. Make sure HANNUTV is open on your TV with Wi-Fi.", Toast.LENGTH_LONG).show();
                            return;
                        }
                        saveTv(code, tvName, "");
                        Toast.makeText(a, "Saved " + tvName + " (" + code + ") for Cloud TV!", Toast.LENGTH_LONG).show();
                        if (onSavedTv != null) onSavedTv.accept(new SavedTv(code, tvName, ""));
                    });
                });
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    // ==================== PHONE SIDE: SEND PLAY & REMOTE CONTROL ====================

    static void sendPlay(PlayerActivity a, SavedTv tv, Consumer<String> onResult) {
        Intent in = a.getIntent();
        String url = in.getStringExtra("url");
        if (url == null || url.isEmpty()) {
            onResult.accept("Wait 2 seconds for movie to start playing on phone first");
            return;
        }
        long pos = a.player != null ? Math.max(0L, a.player.getCurrentPosition()) : 0L;
        String title = a.title != null ? String.valueOf(a.title.getText()) : in.getStringExtra("title");
        if (title == null || title.trim().isEmpty()) title = "HANNUTV";

        // Enrich headers with live WebView Cookie so TV has identical Cloudflare/embed session auth!
        String headersStr = in.getStringExtra("headers");
        try {
            JSONObject hObj = (headersStr != null && headersStr.trim().startsWith("{")) ? new JSONObject(headersStr) : new JSONObject();
            if (!hObj.has("Cookie") && !hObj.has("cookie")) {
                String ck = url.startsWith("http") ? android.webkit.CookieManager.getInstance().getCookie(url) : null;
                if ((ck == null || ck.isEmpty()) && in.hasExtra("pageUrl")) {
                    String pu = in.getStringExtra("pageUrl");
                    if (pu != null && pu.startsWith("http")) ck = android.webkit.CookieManager.getInstance().getCookie(pu);
                }
                if (ck != null && !ck.isEmpty()) hObj.put("Cookie", ck);
            }
            headersStr = hObj.toString();
        } catch (Throwable ignored) {
            if (headersStr == null) headersStr = "{}";
        }

        // If mobile is playing a local materialized Blob .m3u8 file, send its exact playlist text so TV plays the EXACT SAME stream!
        String m3u8Text = "";
        if (url.startsWith("file://")) {
            try {
                java.io.File f = new java.io.File(android.net.Uri.parse(url).getPath());
                if (f.exists() && f.length() > 10 && f.length() < 450000) {
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        for (int n; (n = fis.read(buf)) > 0; ) bos.write(buf, 0, n);
                        m3u8Text = bos.toString("UTF-8");
                    }
                }
            } catch (Throwable ignored) { }
        }

        // Capture the EXACT audio track & language currently playing on mobile!
        int selAudioIdx = -1;
        String selAudioLang = "", selAudioLabel = "", selAudioId = "";
        if (a.player != null) {
            try {
                int idx = 0;
                for (androidx.media3.common.Tracks.Group g : a.player.getCurrentTracks().getGroups()) {
                    if (g.getType() != androidx.media3.common.C.TRACK_TYPE_AUDIO) continue;
                    for (int t = 0; t < g.length; t++) {
                        if (!g.isTrackSupported(t)) continue;
                        if (g.isTrackSelected(t)) {
                            androidx.media3.common.Format f = g.getTrackFormat(t);
                            selAudioIdx = idx;
                            selAudioLang = f.language == null ? "" : f.language;
                            selAudioLabel = PlayerActivity.labelOf(f, R.string.player_audio_n, idx + 1);
                            selAudioId = f.id == null ? "" : f.id;
                            break;
                        }
                        idx++;
                    }
                    if (selAudioIdx >= 0) break;
                }
            } catch (Throwable ignored) { }
        }

        JSONObject cmd = new JSONObject();
        try {
            cmd.put("id", System.currentTimeMillis());
            cmd.put("action", "play");
            cmd.put("directCast", true);
            cmd.put("url", url);
            if (!m3u8Text.isEmpty()) cmd.put("m3u8Text", m3u8Text);
            cmd.put("dash", in.getBooleanExtra("dash", false));
            if (in.hasExtra("streamMime") && in.getStringExtra("streamMime") != null) cmd.put("streamMime", in.getStringExtra("streamMime"));
            cmd.put("headers", headersStr);
            cmd.put("title", title);
            cmd.put("pos", pos);
            cmd.put("viaWarp", !Warp.direct);
            if (selAudioIdx >= 0) cmd.put("audioIndex", selAudioIdx);
            if (!selAudioLang.isEmpty()) cmd.put("audioLang", selAudioLang);
            if (!selAudioLabel.isEmpty()) cmd.put("audioLabel", selAudioLabel);
            if (!selAudioId.isEmpty()) cmd.put("audioId", selAudioId);
            cmd.put("sentAt", System.currentTimeMillis());

            ArrayList<String> subs = in.getStringArrayListExtra("subs");
            JSONArray sa = new JSONArray();
            if (subs != null) for (String s : subs) sa.put(s);
            cmd.put("subs", sa);

            if (in.hasExtra("ghostServer")) cmd.put("ghostServer", in.getStringExtra("ghostServer"));
            if (in.hasExtra("tmdb")) cmd.put("tmdb", in.getStringExtra("tmdb"));
            if (in.hasExtra("mime")) cmd.put("mime", in.getStringExtra("mime"));
            if (in.hasExtra("channel")) cmd.put("channel", in.getStringExtra("channel"));
            if (in.hasExtra("imdb")) cmd.put("imdb", in.getStringExtra("imdb"));
            if (in.hasExtra("series")) cmd.put("series", in.getBooleanExtra("series", false));
            if (in.getIntExtra("season", 0) > 0) cmd.put("season", in.getIntExtra("season", 0));
            if (in.getIntExtra("episode", 0) > 0) cmd.put("episode", in.getIntExtra("episode", 0));
            if (in.hasExtra("pageTitle")) cmd.put("pageTitle", in.getStringExtra("pageTitle"));
            if (in.hasExtra("pageUrl")) cmd.put("pageUrl", in.getStringExtra("pageUrl"));
            if (in.hasExtra("site")) cmd.put("site", in.getStringExtra("site"));
            if (in.hasExtra("siteUrl")) cmd.put("siteUrl", in.getStringExtra("siteUrl"));
            if (in.hasExtra("image")) cmd.put("image", in.getStringExtra("image"));
        } catch (Throwable e) {
            onResult.accept("Failed to prepare stream");
            return;
        }

        net.execute(() -> {
            int code = httpPut("/tvs/" + tv.tvId + "/cmd.json", cmd);
            main.post(() -> {
                if (code >= 200 && code < 300) {
                    activeTvId = tv.tvId;
                    activeTvName = tv.name;
                    activeLastPos = pos;
                    onResult.accept(null);
                } else if (code == 401 || code == 403) {
                    onResult.accept("Firebase permission required: enable /cloudcast write rule in Firebase Console");
                } else {
                    onResult.accept("Could not reach Cloud TV. Check internet connection.");
                }
            });
        });
    }

    /** Live-switches TV audio language to match whatever audio track the user picked on Mobile! */
    static void sendAudioTrack(String tvId, int audioIndex, String audioLang, String audioLabel, String audioId) {
        if (tvId == null || tvId.isEmpty()) return;
        net.execute(() -> {
            try {
                JSONObject cmd = new JSONObject()
                    .put("id", System.currentTimeMillis())
                    .put("action", "setAudio")
                    .put("audioIndex", audioIndex)
                    .put("audioLang", audioLang == null ? "" : audioLang)
                    .put("audioLabel", audioLabel == null ? "" : audioLabel)
                    .put("audioId", audioId == null ? "" : audioId)
                    .put("sentAt", System.currentTimeMillis());
                httpPut("/tvs/" + tvId + "/cmd.json", cmd);
            } catch (Throwable ignored) { }
        });
    }

    static void sendAction(String tvId, String action, Long deltaMs, Runnable onSent) {
        if (tvId == null || tvId.isEmpty()) return;
        net.execute(() -> {
            try {
                JSONObject cmd = new JSONObject()
                    .put("id", System.currentTimeMillis())
                    .put("action", action)
                    .put("sentAt", System.currentTimeMillis());
                if (deltaMs != null) cmd.put("delta", deltaMs.longValue());
                httpPut("/tvs/" + tvId + "/cmd.json", cmd);
            } catch (Throwable ignored) { }
            if (onSent != null) main.post(onSent);
        });
    }

    private static String fmtTime(long ms) {
        if (ms <= 0) return "0:00";
        long sec = ms / 1000;
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, s) : String.format(Locale.US, "%d:%02d", m, s);
    }

    /** Sleek Cloud TV Remote Control dialog (works over Mobile Data or from anywhere in the world). */
    static void showRemoteDialog(PlayerActivity a) {
        if (a == null || a.isFinishing() || activeTvId == null) return;
        final String tvId = activeTvId;
        final String tvName = activeTvName != null ? activeTvName : "HANNUTV";
        final boolean[] isPlaying = {true};
        final boolean[] open = {true};

        Dialog dlg = new Dialog(a);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Home.dp(a, 22);
        box.setPadding(pad, pad, pad, Home.dp(a, 18));
        GradientDrawable bg = Home.rounded(0xFF16131C, Home.dp(a, 18));
        bg.setStroke(Home.dp(a, 1), 0x33FFFFFF);
        box.setBackground(bg);

        LinearLayout hdr = new LinearLayout(a);
        hdr.setGravity(Gravity.CENTER);
        ImageView tvIc = new ImageView(a);
        tvIc.setImageResource(R.drawable.ic_tv);
        tvIc.setColorFilter(Home.GREEN);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(Home.dp(a, 24), Home.dp(a, 24));
        icLp.rightMargin = Home.dp(a, 10);
        hdr.addView(tvIc, icLp);

        TextView head = new TextView(a);
        head.setText(tvName + "  \u00B7  Cloud TV");
        head.setTextColor(Home.TEXT);
        head.setTextSize(17);
        head.setTypeface(null, Typeface.BOLD);
        hdr.addView(head);
        box.addView(hdr);

        TextView sub = new TextView(a);
        sub.setText(a.title != null ? a.title.getText() : "Playing on TV");
        sub.setTextColor(Home.MUTED);
        sub.setTextSize(13);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Home.dp(a, 6), 0, Home.dp(a, 4));
        box.addView(sub);

        TextView posTxt = new TextView(a);
        posTxt.setText("Connected over Internet (" + tvId + ")");
        posTxt.setTextColor(Home.GREEN);
        posTxt.setTextSize(12);
        posTxt.setGravity(Gravity.CENTER);
        posTxt.setPadding(0, 0, 0, Home.dp(a, 18));
        box.addView(posTxt);

        // Controls Row: -10s | Pause/Play | +10s
        LinearLayout ctrlRow = new LinearLayout(a);
        ctrlRow.setGravity(Gravity.CENTER);

        TextView rew = remotePill(a, "-10s", Home.CARD_HI, Color.WHITE);
        TextView playPause = remotePill(a, "Pause", Home.ACCENT, Color.WHITE);
        TextView fwd = remotePill(a, "+10s", Home.CARD_HI, Color.WHITE);

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.setMargins(Home.dp(a, 6), 0, Home.dp(a, 6), 0);
        ctrlRow.addView(rew, cp);
        ctrlRow.addView(playPause, cp);
        ctrlRow.addView(fwd, cp);
        box.addView(ctrlRow);

        rew.setOnClickListener(v -> {
            sendAction(tvId, "seek", -10000L, null);
            Toast.makeText(a, "-10s sent to TV", Toast.LENGTH_SHORT).show();
        });
        fwd.setOnClickListener(v -> {
            sendAction(tvId, "seek", 10000L, null);
            Toast.makeText(a, "+10s sent to TV", Toast.LENGTH_SHORT).show();
        });
        playPause.setOnClickListener(v -> {
            if (isPlaying[0]) {
                isPlaying[0] = false;
                playPause.setText("Play");
                sendAction(tvId, "pause", null, null);
            } else {
                isPlaying[0] = true;
                playPause.setText("Pause");
                sendAction(tvId, "resume", null, null);
            }
        });

        // Bottom Actions: Stop on TV & Resume Here | Keep Playing on TV
        TextView stopBtn = new TextView(a);
        stopBtn.setText("Stop on TV & Resume on Phone");
        stopBtn.setTextColor(Color.WHITE);
        stopBtn.setTextSize(14);
        stopBtn.setTypeface(null, Typeface.BOLD);
        stopBtn.setGravity(Gravity.CENTER);
        stopBtn.setPadding(Home.dp(a, 18), Home.dp(a, 11), Home.dp(a, 18), Home.dp(a, 11));
        stopBtn.setBackground(Home.rounded(0xFF2D2230, Home.dp(a, 12)));
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-1, -2);
        sbp.topMargin = Home.dp(a, 18);
        box.addView(stopBtn, sbp);

        TextView closeBtn = new TextView(a);
        closeBtn.setText("Minimize (Keep Playing on TV)");
        closeBtn.setTextColor(Home.MUTED);
        closeBtn.setTextSize(13);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(Home.dp(a, 14), Home.dp(a, 12), Home.dp(a, 14), Home.dp(a, 4));
        box.addView(closeBtn, new LinearLayout.LayoutParams(-1, -2));

        stopBtn.setOnClickListener(v -> {
            open[0] = false;
            sendAction(tvId, "stop", null, null);
            activeTvId = null;
            activeTvName = null;
            a.casting = null;
            if (a.player != null) {
                if (activeLastPos > 0) a.player.seekTo(activeLastPos);
                a.player.play();
            }
            a.refreshChips();
            dlg.dismiss();
        });
        closeBtn.setOnClickListener(v -> dlg.dismiss());

        // Live status poller while Remote Dialog is open
        Runnable pollStatus = new Runnable() {
            @Override public void run() {
                if (!open[0] || a.isFinishing()) return;
                net.execute(() -> {
                    String raw = httpGet("/tvs/" + tvId + "/status.json");
                    if (raw != null && raw.trim().startsWith("{")) {
                        try {
                            JSONObject st = new JSONObject(raw);
                            boolean pl = st.optBoolean("playing", true);
                            long p = st.optLong("pos", 0L);
                            long d = st.optLong("dur", 0L);
                            if (p > 0) activeLastPos = p;
                            main.post(() -> {
                                if (!open[0] || a.isFinishing()) return;
                                isPlaying[0] = pl;
                                playPause.setText(pl ? "Pause" : "Play");
                                if (d > 0) posTxt.setText((pl ? "Playing" : "Paused") + " on TV  \u00B7  " + fmtTime(p) + " / " + fmtTime(d));
                                else if (p > 0) posTxt.setText((pl ? "Playing" : "Paused") + " on TV  \u00B7  " + fmtTime(p));
                            });
                        } catch (Throwable ignored) { }
                    }
                });
                main.postDelayed(this, 2500L);
            }
        };

        dlg.setOnDismissListener(d -> {
            open[0] = false;
            main.removeCallbacks(pollStatus);
        });
        dlg.setContentView(box);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dlg.getWindow().setLayout(Home.dp(a, 320), -2);
        }
        dlg.show();
        main.post(pollStatus);
    }

    private static TextView remotePill(Context c, String text, int bgColor, int txtColor) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(txtColor);
        t.setTextSize(14);
        t.setTypeface(null, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(Home.dp(c, 74));
        t.setPadding(Home.dp(c, 16), Home.dp(c, 11), Home.dp(c, 16), Home.dp(c, 11));
        t.setBackground(Home.rounded(bgColor, Home.dp(c, 22)));
        return t;
    }
}
