package me.champdev.weblock;

import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.net.InetAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Configures WebViews for genuine Android Mobile Chrome compatibility on BOTH Phones and Android TVs:
 * - Preserves the device's REAL Chromium version so Sec-CH-UA Client Hints never mismatch and older
 *   Android TV WebViews never receive unsupported ES2023 JS bundles.
 * - Strips "; wv" / "Version/4.0" and ensures "Mobile" is present before "Safari/" on TVs so Adsterra
 *   and streaming embeds deliver the same fast mobile experience as phones.
 * - Strips X-Requested-With header, injects window.chrome + maxTouchPoints=5 + webdriver=false.
 */
final class AdWebHelper {
    static final String REFERER_URL = "https://hannutv.blogspot.com/";
    private static final String FALLBACK_UA =
        "Mozilla/5.0 (Linux; Android 11; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Mobile Safari/537.36";

    static final String CHROME_SHIM = "(function(){"
        + "try{"
        + "if(!window.chrome){Object.defineProperty(window,'chrome',{value:{runtime:{},app:{isInstalled:false},csi:function(){return {};},loadTimes:function(){return {};}},writable:true,configurable:true});}"
        + "Object.defineProperty(navigator,'webdriver',{get:function(){return false;},configurable:true});"
        + "if(!navigator.maxTouchPoints||navigator.maxTouchPoints<1){Object.defineProperty(navigator,'maxTouchPoints',{get:function(){return 5;},configurable:true});}"
        + "if(!navigator.languages||navigator.languages.length===0){Object.defineProperty(navigator,'languages',{get:function(){return ['en-IN','en-US','en'];},configurable:true});}"
        + "}catch(e){}"
        + "})();";

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile long lastDnsWarmAt;

    /**
     * Cleans any Android WebView User-Agent into a clean Mobile Chrome UA while preserving
     * the real Chromium version installed on the device.
     */
    static String cleanChromeUa(String rawUa) {
        if (rawUa == null || rawUa.trim().isEmpty()) return FALLBACK_UA;
        String ua = rawUa
            .replace("; wv)", ")")
            .replace("; wv", "")
            .replace(" Version/4.0", "")
            .replace("Android TV", "Android")
            .replace("SMART-TV", "Android");
        // Ensure "Mobile" token is present right before "Safari/" on Android TVs
        if (!ua.contains("Mobile") && ua.contains("Safari/")) {
            ua = ua.replace("Safari/", "Mobile Safari/");
        }
        return ua;
    }

    @SuppressWarnings("deprecation")
    static void configureChromeLike(WebView wv, boolean allowMultiWindow) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowContentAccess(true);
        s.setAllowFileAccess(true);
        s.setLoadsImagesAutomatically(true);
        s.setBlockNetworkImage(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(allowMultiWindow);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        s.setUserAgentString(cleanChromeUa(s.getUserAgentString()));

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, Collections.emptySet());
            }
        } catch (Throwable ignored) { }

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(wv, CHROME_SHIM, Collections.singleton("*"));
            }
        } catch (Throwable ignored) { }

        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(wv, true);
        } catch (Throwable ignored) { }
    }

    static void injectShimFallback(WebView wv) {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                wv.evaluateJavascript(CHROME_SHIM, null);
            }
        } catch (Throwable ignored) { }
    }

    static Map<String, String> refererHeaders() {
        Map<String, String> h = new HashMap<>();
        h.put("Referer", REFERER_URL);
        h.put("Accept-Language", "en-IN,en-US;q=0.9,en;q=0.8");
        return h;
    }

    /** Pre-warms DNS cache for Adsterra hosts in background (safe & fast on Android TV). */
    static void prewarmDns(String[] smartlinks) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastDnsWarmAt < 60000L) return;
        lastDnsWarmAt = now;
        App.io.execute(() -> {
            String[] fixed = {"bancadeltempoidea.org", "www.highperformanceformat.com"};
            for (String h : fixed) {
                try { InetAddress.getByName(h); } catch (Throwable ignored) { }
            }
            if (smartlinks != null) {
                for (String u : smartlinks) {
                    if (u == null || !u.startsWith("http")) continue;
                    try {
                        String host = android.net.Uri.parse(u).getHost();
                        if (host != null && !host.isEmpty()) InetAddress.getByName(host);
                    } catch (Throwable ignored) { }
                }
            }
        });
    }

    /**
     * Ensures ad WebViews bypass Cloudflare WARP immediately without stalling on Warp.State.CONNECTING.
     */
    static void runDirectFast(Runnable action) {
        if (action == null) return;
        final boolean[] ran = {false};
        Runnable once = () -> {
            if (ran[0]) return;
            ran[0] = true;
            action.run();
        };
        if (WebActivity.active != null) {
            main.post(once);
            return;
        }
        Warp.direct = true;
        if (Warp.state == Warp.State.ON) {
            Warp.route(false, once);
            main.postDelayed(once, 300);
        } else {
            main.post(once);
        }
    }
}
