package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Smart TV Link button (replaces top-bar / rail Notification Bell):
 * - Zero external compile-time dependencies (pure-Java ISO/IEC 18004 QR generator + reflection GMS scanner).
 * - Automatically detects Android TV vs Mobile via App.tv:
 *   * Android TV: displays a crisp scannable QR Code of the TV's permanent Cloud TV Code.
 *   * Mobile: shows Saved Cloud TVs + "Connect TV (Scan QR)" which opens the phone camera directly
 *     (via Google Play Services Code Scanner) and saves the scanned TV permanently.
 */
final class TvLinkHelper {

    static void open(Activity a, Runnable onUpdated) {
        if (a == null || a.isFinishing()) return;
        if (App.tv) {
            showTvQrDialog(a);
        } else {
            showMobileConnectDialog(a, onUpdated);
        }
    }

    /** Android TV: Shows large QR Code + 6-character Cloud TV Code. */
    static void showTvQrDialog(Activity a) {
        CloudCast.forceRegisterTvNow(a);
        String code = CloudCast.tvId();
        String tvName = "HANNUTV";
        try {
            String n = Cast.tvName(a);
            if (n != null && !n.trim().isEmpty()) tvName = n.trim();
        } catch (Throwable ignored) { }

        String shortName = tvName.length() > 22 ? tvName.substring(0, 22).trim() : tvName;
        String payload = "HANNUTV:" + code + "|" + shortName;

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Home.dp(a, 24);
        box.setPadding(p, Home.dp(a, 20), p, Home.dp(a, 18));

        TextView title = new TextView(a);
        title.setText("Link Phone to " + tvName);
        title.setTextColor(Home.TEXT);
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView sub = new TextView(a);
        sub.setText("Scan this QR code from HANNUTV on your phone to connect permanently (works on Mobile Data & anywhere).");
        sub.setTextColor(Home.MUTED);
        sub.setTextSize(13);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Home.dp(a, 6), 0, Home.dp(a, 16));
        box.addView(sub);

        int qrSize = Home.dp(a, 210);
        Bitmap qr = makeQrBitmap(payload, qrSize);
        if (qr != null) {
            LinearLayout qrWrap = new LinearLayout(a);
            qrWrap.setGravity(Gravity.CENTER);
            qrWrap.setPadding(Home.dp(a, 10), Home.dp(a, 10), Home.dp(a, 10), Home.dp(a, 10));
            qrWrap.setBackground(Home.rounded(Color.WHITE, Home.dp(a, 14)));
            ImageView qrView = new ImageView(a);
            qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            qrView.setImageBitmap(qr);
            qrWrap.addView(qrView, new LinearLayout.LayoutParams(qrSize, qrSize));
            box.addView(qrWrap);
        }

        TextView codeLbl = new TextView(a);
        codeLbl.setText("CLOUD TV CODE");
        codeLbl.setTextColor(Home.MUTED);
        codeLbl.setTextSize(11);
        codeLbl.setPadding(0, Home.dp(a, 14), 0, Home.dp(a, 2));
        box.addView(codeLbl);

        TextView codeView = new TextView(a);
        codeView.setText(code);
        codeView.setTextColor(Home.GREEN);
        codeView.setTextSize(30);
        codeView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        codeView.setLetterSpacing(0.18f);
        codeView.setGravity(Gravity.CENTER);
        box.addView(codeView);

        TextView closeBtn = new TextView(a);
        closeBtn.setText("Close");
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setTextSize(15);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setPadding(Home.dp(a, 30), Home.dp(a, 10), Home.dp(a, 30), Home.dp(a, 10));
        closeBtn.setBackground(Home.rounded(Home.ACCENT, Home.dp(a, 22)));
        closeBtn.setFocusable(true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.topMargin = Home.dp(a, 16);
        box.addView(closeBtn, clp);

        AlertDialog dlg = new AlertDialog.Builder(a).setView(box).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawable(Home.rounded(Home.CARD, Home.dp(a, 18)));
        closeBtn.setOnClickListener(v -> dlg.dismiss());
        dlg.show();
        closeBtn.requestFocus();
    }

    /** Mobile: Shows permanently saved Cloud TVs + Direct Camera QR Connect button. */
    static void showMobileConnectDialog(Activity a, Runnable onUpdated) {
        List<CloudCast.SavedTv> saved = CloudCast.savedTvs();

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Home.dp(a, 20);
        box.setPadding(p, Home.dp(a, 20), p, Home.dp(a, 14));

        ImageView ic = new ImageView(a);
        ic.setImageResource(R.drawable.ic_tv);
        ic.setColorFilter(saved.isEmpty() ? Home.ACCENT : Home.GREEN);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Home.dp(a, 42), Home.dp(a, 42));
        ilp.bottomMargin = Home.dp(a, 10);
        box.addView(ic, ilp);

        TextView title = new TextView(a);
        title.setText("HANNUTV Link TV");
        title.setTextColor(Home.TEXT);
        title.setTextSize(19);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView sub = new TextView(a);
        sub.setText(saved.isEmpty()
            ? "Scan the QR code on your Android TV to connect permanently. Works on Mobile Data & from anywhere!"
            : "Your connected TVs stay saved permanently. Tap Connect to scan another TV QR code.");
        sub.setTextColor(Home.MUTED);
        sub.setTextSize(13);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Home.dp(a, 6), 0, Home.dp(a, 14));
        box.addView(sub);

        AlertDialog dlg = new AlertDialog.Builder(a).setView(box).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawable(Home.rounded(Home.CARD, Home.dp(a, 18)));

        for (CloudCast.SavedTv tv : saved) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Home.dp(a, 12), Home.dp(a, 10), Home.dp(a, 12), Home.dp(a, 10));
            row.setBackground(Home.rounded(Home.CARD_HI, Home.dp(a, 12)));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = Home.dp(a, 8);

            LinearLayout info = new LinearLayout(a);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView tn = new TextView(a);
            tn.setText(tv.name);
            tn.setTextColor(Home.TEXT);
            tn.setTextSize(14);
            tn.setTypeface(null, Typeface.BOLD);
            TextView tc = new TextView(a);
            tc.setText("Saved Permanent \u00B7 Code: " + tv.tvId);
            tc.setTextColor(Home.GREEN);
            tc.setTextSize(11);
            info.addView(tn);
            info.addView(tc);
            row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));

            TextView rm = new TextView(a);
            rm.setText("Remove");
            rm.setTextColor(Home.ACCENT);
            rm.setTextSize(12);
            rm.setTypeface(null, Typeface.BOLD);
            rm.setPadding(Home.dp(a, 10), Home.dp(a, 6), Home.dp(a, 6), Home.dp(a, 6));
            rm.setOnClickListener(v -> {
                CloudCast.removeSavedTv(tv.tvId);
                dlg.dismiss();
                if (onUpdated != null) onUpdated.run();
                showMobileConnectDialog(a, onUpdated);
            });
            row.addView(rm);
            box.addView(row, rlp);
        }

        // Primary Connect Button -> Opens Camera Directly to Scan TV QR Code!
        TextView scanBtn = new TextView(a);
        scanBtn.setText("Connect TV (Scan QR)");
        scanBtn.setTextColor(Color.WHITE);
        scanBtn.setTextSize(15);
        scanBtn.setTypeface(null, Typeface.BOLD);
        scanBtn.setGravity(Gravity.CENTER);
        scanBtn.setPadding(Home.dp(a, 18), Home.dp(a, 12), Home.dp(a, 18), Home.dp(a, 12));
        scanBtn.setBackground(Home.rounded(Home.ACCENT, Home.dp(a, 24)));
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(-1, -2);
        sblp.topMargin = Home.dp(a, 6);
        box.addView(scanBtn, sblp);

        TextView manualBtn = new TextView(a);
        manualBtn.setText("Enter TV Code Manually");
        manualBtn.setTextColor(Home.TEXT);
        manualBtn.setTextSize(13);
        manualBtn.setTypeface(null, Typeface.BOLD);
        manualBtn.setGravity(Gravity.CENTER);
        manualBtn.setPadding(Home.dp(a, 16), Home.dp(a, 11), Home.dp(a, 16), Home.dp(a, 11));
        manualBtn.setBackground(Home.rounded(Home.CARD_HI, Home.dp(a, 22)));
        LinearLayout.LayoutParams mblp = new LinearLayout.LayoutParams(-1, -2);
        mblp.topMargin = Home.dp(a, 8);
        box.addView(manualBtn, mblp);

        TextView closeBtn = new TextView(a);
        closeBtn.setText("Close");
        closeBtn.setTextColor(Home.MUTED);
        closeBtn.setTextSize(13);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(Home.dp(a, 16), Home.dp(a, 12), Home.dp(a, 16), Home.dp(a, 4));
        box.addView(closeBtn, new LinearLayout.LayoutParams(-1, -2));

        scanBtn.setOnClickListener(v -> {
            dlg.dismiss();
            startCameraQrScan(a, onUpdated);
        });
        manualBtn.setOnClickListener(v -> {
            dlg.dismiss();
            CloudCast.showPairByCodeDialog(a, onUpdated);
        });
        closeBtn.setOnClickListener(v -> dlg.dismiss());

        dlg.show();
    }

    /**
     * Opens Google Play Services direct camera QR scanner (zero manifest / permission changes required)
     * via safe reflection so it compiles with zero hard dependencies and works immediately once
     * play-services-code-scanner is included in app/build.gradle.
     */
    /** Player Connect TV: Opens camera directly, scans TV QR, saves permanently AND plays the current show immediately! */
    static void scanAndPlayOnTv(PlayerActivity a) {
        if (a == null || a.isFinishing()) return;
        startCameraQrScan(a, savedTv -> {
            if (!a.isFinishing() && savedTv != null) {
                a.castToCloud(savedTv);
            }
        });
    }

    static void startCameraQrScan(Activity a, Runnable onUpdated) {
        startCameraQrScan(a, tv -> { if (onUpdated != null) onUpdated.run(); });
    }

    static void startCameraQrScan(Activity a, java.util.function.Consumer<CloudCast.SavedTv> onSavedTv) {
        if (a == null || a.isFinishing()) return;
        try {
            Class<?> builderCls = Class.forName("com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions$Builder");
            Class<?> optionsCls = Class.forName("com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions");
            Class<?> scanningCls = Class.forName("com.google.mlkit.vision.codescanner.GmsBarcodeScanning");
            Class<?> scannerCls = Class.forName("com.google.mlkit.vision.codescanner.GmsBarcodeScanner");
            Class<?> barcodeCls = Class.forName("com.google.mlkit.vision.barcode.common.Barcode");
            Class<?> taskCls = Class.forName("com.google.android.gms.tasks.Task");
            Class<?> onSuccCls = Class.forName("com.google.android.gms.tasks.OnSuccessListener");
            Class<?> onFailCls = Class.forName("com.google.android.gms.tasks.OnFailureListener");

            Object builder = builderCls.getDeclaredConstructor().newInstance();
            // 256 == Barcode.FORMAT_QR_CODE
            builderCls.getMethod("setBarcodeFormats", int.class, int[].class).invoke(builder, 256, new int[0]);
            try { builderCls.getMethod("enableAutoZoom").invoke(builder); } catch (Throwable ignored) { }
            Object options = builderCls.getMethod("build").invoke(builder);

            Object scanner = scanningCls.getMethod("getClient", Context.class, optionsCls).invoke(null, a, options);
            Object task = scannerCls.getMethod("startScan").invoke(scanner);

            final Method getRawValue = barcodeCls.getMethod("getRawValue");
            Object onSuccess = Proxy.newProxyInstance(onSuccCls.getClassLoader(), new Class<?>[]{onSuccCls}, (proxy, method, args) -> {
                if ("onSuccess".equals(method.getName()) && args != null && args.length > 0 && args[0] != null) {
                    try {
                        String raw = (String) getRawValue.invoke(args[0]);
                        App.main.post(() -> handleScannedPayload(a, raw, onSavedTv));
                    } catch (Throwable ignored) { }
                }
                return null;
            });

            Object onFailure = Proxy.newProxyInstance(onFailCls.getClassLoader(), new Class<?>[]{onFailCls}, (proxy, method, args) -> {
                if ("onFailure".equals(method.getName())) {
                    App.main.post(() -> {
                        if (a.isFinishing()) return;
                        Toast.makeText(a, "Camera QR scanner unavailable. Enter TV code shown on your TV.", Toast.LENGTH_LONG).show();
                        CloudCast.showPairByCodeDialog(a, onSavedTv);
                    });
                }
                return null;
            });

            taskCls.getMethod("addOnSuccessListener", onSuccCls).invoke(task, onSuccess);
            taskCls.getMethod("addOnFailureListener", onFailCls).invoke(task, onFailure);
        } catch (Throwable t) {
            Toast.makeText(a, "Enter the 6-character Code shown on your TV.", Toast.LENGTH_SHORT).show();
            CloudCast.showPairByCodeDialog(a, onSavedTv);
        }
    }

    private static void handleScannedPayload(Activity a, String raw, java.util.function.Consumer<CloudCast.SavedTv> onSavedTv) {
        if (raw == null || raw.trim().isEmpty()) {
            Toast.makeText(a, "Invalid QR code", Toast.LENGTH_SHORT).show();
            return;
        }
        String text = raw.trim();
        String code = text;
        String fallbackName = "HANNUTV";
        if (text.toUpperCase(Locale.ROOT).startsWith("HANNUTV:")) {
            String rest = text.substring(8).trim();
            int bar = rest.indexOf('|');
            if (bar > 0) {
                code = rest.substring(0, bar).trim();
                fallbackName = rest.substring(bar + 1).trim();
            } else {
                code = rest;
            }
        }
        code = code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (code.length() < 4) {
            Toast.makeText(a, "Not a valid HANNUTV TV QR code", Toast.LENGTH_LONG).show();
            return;
        }
        CloudCast.verifyAndSaveCode(a, code, fallbackName, onSavedTv);
    }

    // ==================== PURE-JAVA ISO/IEC 18004 QR CODE GENERATOR (V1-V3, EC LEVEL M, ZERO LIBS) ====================

    static Bitmap makeQrBitmap(String text, int targetPx) {
        try {
            boolean[][] grid = encodeQr(text);
            int n = grid.length;
            int quiet = 2;
            int total = n + quiet * 2;
            int scale = Math.max(1, targetPx / total);
            int dim = total * scale;
            int[] pixels = new int[dim * dim];
            java.util.Arrays.fill(pixels, Color.WHITE);
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    if (!grid[y][x]) continue;
                    int py0 = (y + quiet) * scale;
                    int px0 = (x + quiet) * scale;
                    for (int dy = 0; dy < scale; dy++) {
                        int row = (py0 + dy) * dim + px0;
                        for (int dx = 0; dx < scale; dx++) {
                            pixels[row + dx] = Color.BLACK;
                        }
                    }
                }
            }
            Bitmap bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, dim, 0, 0, dim, dim);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int gfMul(int a, int b) {
        int res = 0;
        for (int i = 0; i < 8; i++) {
            if ((b & 1) != 0) res ^= a;
            int hi = a & 0x80;
            a = (a << 1) & 0xFF;
            if (hi != 0) a ^= 0x1D;
            b >>>= 1;
        }
        return res;
    }

    private static int[] rsCompute(int[] data, int ecLen) {
        int[] gen = new int[]{1};
        int root = 1;
        for (int i = 0; i < ecLen; i++) {
            int[] nxt = new int[gen.length + 1];
            for (int j = 0; j < gen.length; j++) {
                nxt[j] ^= gen[j];
                nxt[j + 1] ^= gfMul(gen[j], root);
            }
            gen = nxt;
            root = gfMul(root, 2);
        }
        int[] rem = new int[ecLen];
        for (int b : data) {
            int factor = b ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            for (int i = 0; i < ecLen; i++) {
                rem[i] ^= gfMul(gen[i + 1], factor);
            }
        }
        return rem;
    }

    private static int formatBits(int ecBits, int mask) {
        int data = (ecBits << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        }
        return ((data << 10) | rem) ^ 0x5412;
    }

    private static boolean[][] encodeQr(String text) {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        // {size, dataCap, ecLen, alignCenter} for Versions 1-M, 2-M, 3-M
        int[][] specs = {
            {21, 16, 10, 0},
            {25, 28, 16, 18},
            {29, 44, 26, 22}
        };
        int[] sp = specs[2];
        for (int[] s : specs) {
            if (raw.length <= s[1] - 2) { sp = s; break; }
        }
        int len = Math.min(raw.length, sp[1] - 2);
        int size = sp[0], dataCap = sp[1], ecLen = sp[2], align = sp[3];

        // Build byte-mode data codewords (mode 0100 + 8-bit length + payload + 4-bit terminator + padding)
        int[] bits = new int[dataCap * 8];
        int bp = 0;
        for (int i = 3; i >= 0; i--) bits[bp++] = (4 >>> i) & 1;
        for (int i = 7; i >= 0; i--) bits[bp++] = (len >>> i) & 1;
        for (int k = 0; k < len; k++) {
            int b = raw[k] & 0xFF;
            for (int i = 7; i >= 0; i--) bits[bp++] = (b >>> i) & 1;
        }
        int term = Math.min(4, bits.length - bp);
        bp += term;
        while ((bp & 7) != 0) bp++;

        int[] codewords = new int[dataCap];
        int cwCount = bp / 8;
        for (int i = 0; i < cwCount; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) v = (v << 1) | bits[i * 8 + j];
            codewords[i] = v;
        }
        for (int i = cwCount, p = 0; i < dataCap; i++, p++) {
            codewords[i] = (p & 1) == 0 ? 0xEC : 0x11;
        }

        int[] ec = rsCompute(codewords, ecLen);
        int[] allCw = new int[dataCap + ecLen];
        System.arraycopy(codewords, 0, allCw, 0, dataCap);
        System.arraycopy(ec, 0, allCw, dataCap, ecLen);

        boolean[][] mod = new boolean[size][size];
        boolean[][] fn = new boolean[size][size];

        drawFinder(mod, fn, size, 3, 3);
        drawFinder(mod, fn, size, size - 4, 3);
        drawFinder(mod, fn, size, 3, size - 4);

        for (int i = 0; i < size; i++) {
            if (!fn[6][i]) { mod[6][i] = (i & 1) == 0; fn[6][i] = true; }
            if (!fn[i][6]) { mod[i][6] = (i & 1) == 0; fn[i][6] = true; }
        }
        if (align > 0) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    mod[align + dy][align + dx] = dist != 1;
                    fn[align + dy][align + dx] = true;
                }
            }
        }
        mod[size - 8][8] = true;
        fn[size - 8][8] = true;
        for (int i = 0; i < 9; i++) { fn[8][i] = true; fn[i][8] = true; }
        for (int i = 0; i < 8; i++) { fn[8][size - 1 - i] = true; fn[size - 1 - i][8] = true; }

        int bitIdx = 0, totalBits = allCw.length * 8;
        boolean up = true;
        for (int x = size - 1; x > 0; x -= 2) {
            if (x == 6) x--;
            for (int step = 0; step < size; step++) {
                int y = up ? (size - 1 - step) : step;
                for (int dx = 0; dx >= -1; dx--) {
                    int xx = x + dx;
                    if (!fn[y][xx]) {
                        boolean b = false;
                        if (bitIdx < totalBits) {
                            b = ((allCw[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        mod[y][xx] = b;
                    }
                }
            }
            up = !up;
        }

        boolean[][] best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = applyMask(mod, fn, size, mask);
            int score = penalty(cand, size);
            if (score < bestScore) { bestScore = score; best = cand; }
        }
        return best;
    }

    private static void drawFinder(boolean[][] mod, boolean[][] fn, int size, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx, y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    mod[y][x] = dist != 2 && dist != 4;
                    fn[y][x] = true;
                }
            }
        }
    }

    private static boolean[][] applyMask(boolean[][] mod, boolean[][] fn, int size, int mask) {
        boolean[][] out = new boolean[size][size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean v = mod[y][x];
                if (!fn[y][x]) {
                    boolean inv;
                    switch (mask) {
                        case 0: inv = ((y + x) & 1) == 0; break;
                        case 1: inv = (y & 1) == 0; break;
                        case 2: inv = (x % 3) == 0; break;
                        case 3: inv = ((y + x) % 3) == 0; break;
                        case 4: inv = (((y / 2) + (x / 3)) & 1) == 0; break;
                        case 5: inv = ((y * x) % 2) + ((y * x) % 3) == 0; break;
                        case 6: inv = ((((y * x) % 2) + ((y * x) % 3)) & 1) == 0; break;
                        default: inv = ((((y + x) % 2) + ((y * x) % 3)) & 1) == 0; break;
                    }
                    if (inv) v = !v;
                }
                out[y][x] = v;
            }
        }
        int fb = formatBits(0, mask);   // EC Level M = 0
        for (int i = 0; i < 6; i++) out[i][8] = ((fb >>> i) & 1) != 0;
        out[7][8] = ((fb >>> 6) & 1) != 0;
        out[8][8] = ((fb >>> 7) & 1) != 0;
        out[8][7] = ((fb >>> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) out[8][14 - i] = ((fb >>> i) & 1) != 0;
        for (int i = 0; i < 8; i++) out[8][size - 1 - i] = ((fb >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) out[size - 15 + i][8] = ((fb >>> i) & 1) != 0;
        out[size - 8][8] = true;
        return out;
    }

    private static int penalty(boolean[][] g, int size) {
        int score = 0, dark = 0;
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 0; x < size; x++) {
                if (g[y][x]) dark++;
                if (x > 0) {
                    if (g[y][x] == g[y][x - 1]) run++;
                    else { if (run >= 5) score += run - 2; run = 1; }
                }
            }
            if (run >= 5) score += run - 2;
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (g[y][x] == g[y - 1][x]) run++;
                else { if (run >= 5) score += run - 2; run = 1; }
            }
            if (run >= 5) score += run - 2;
        }
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = g[y][x];
                if (c == g[y][x + 1] && c == g[y + 1][x] && c == g[y + 1][x + 1]) score += 3;
            }
        }
        score += Math.abs(dark * 20 / (size * size) - 10) * 10;
        return score;
    }
}
