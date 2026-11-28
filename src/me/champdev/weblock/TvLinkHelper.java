package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Smart TV Link button handler (replaces top-bar / rail Notification Bell):
 * - Automatically detects Android TV vs Mobile via App.tv
 * - On Android TV: displays a crisp scannable QR Code of the TV's permanent Cloud TV Code
 * - On Mobile: shows Saved Cloud TVs + a direct "Connect TV (Scan QR)" button that opens
 *   the phone's camera directly, scans the TV QR code, and saves it permanently for Anywhere Casting!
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

    /** Generates a crisp black-on-white QR code Bitmap for the given payload using ZXing Core. */
    static Bitmap makeQrBitmap(String payload, int sizePx) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 2);
            BitMatrix matrix = new QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
            int w = matrix.getWidth(), h = matrix.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int off = y * w;
                for (int x = 0; x < w; x++) {
                    pixels[off + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, w, 0, 0, w, h);
            return bmp;
        } catch (Throwable ignored) {
            return null;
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

        String payload = "HANNUTV:" + code + "|" + tvName;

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

        // List permanently saved Cloud TVs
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

    /** Opens Google Play Services direct camera QR scanner (zero manifest / permission issues) & saves scanned TV permanently! */
    static void startCameraQrScan(Activity a, Runnable onUpdated) {
        if (a == null || a.isFinishing()) return;
        try {
            GmsBarcodeScannerOptions options = new GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build();
            GmsBarcodeScanner scanner = GmsBarcodeScanning.getClient(a, options);
            scanner.startScan()
                .addOnSuccessListener(barcode -> {
                    String raw = barcode != null ? barcode.getRawValue() : null;
                    handleScannedPayload(a, raw, onUpdated);
                })
                .addOnCanceledListener(() -> {
                    // User closed camera
                })
                .addOnFailureListener(e -> {
                    Toast.makeText(a, "Camera QR scanner unavailable on this device. Enter TV code manually.", Toast.LENGTH_LONG).show();
                    CloudCast.showPairByCodeDialog(a, onUpdated);
                });
        } catch (Throwable t) {
            Toast.makeText(a, "Enter your 6-character Cloud TV Code.", Toast.LENGTH_SHORT).show();
            CloudCast.showPairByCodeDialog(a, onUpdated);
        }
    }

    private static void handleScannedPayload(Activity a, String raw, Runnable onUpdated) {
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
        CloudCast.verifyAndSaveCode(a, code, fallbackName, onUpdated);
    }
}
