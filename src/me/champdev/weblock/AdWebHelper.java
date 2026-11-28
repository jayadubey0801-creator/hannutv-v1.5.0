package me.champdev.weblock;

import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Configures ad WebViews to look like genuine modern Android Mobile Chrome on BOTH phones and Android TVs:
 * - On Android TV, replaces TV/outdated User-Agent with modern Android Mobile Chrome UA so Adsterra
 *   serves the same live 320x50 banner & Smartlink inventory as phones.
 * - Strips X-Requested-With header, injects window.chrome + maxTouchPoints=5 + webdriver=false.
 * - Provides fast direct-route helper that NEVER stalls waiting for WARP to connect.
 */
final class AdWebHelper {
    static final String REFERER_URL = "https://hannutv.blogspot.com/";
    static final String MODERN_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36";

    static final String CHROME_SHIM = "(function(){"
        + "try{"
        + "if(!window.chrome){Object.defineProperty(window,'chrome',{value:{runtime:{},app:{isInstalled:false},csi:function(){return {};},loadTimes:function(){return {};}},writable:true,configurable:true});}"
        + "Object.defineProperty(navigator,'webdriver',{get:function(){return false;},configurable:true});"
        + "if(!navigator.maxTouchPoints||navigator.maxTouchPoints<1){Object.defineProperty(navigator,'maxTouchPoints',{get:function(){return 5;},configurable:true});}"
        + "if(!navigator.languages||navigator.languages.length===0){Object.defineProperty(navigator,'languages',{get:function(){return ['en-IN','en-US','en'];},configurable:true});}"
        + "}catch(e){}"
        + "})();";

    private static final Handler main = new Handler(Looper.getMainLooper());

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

        if (App.tv) {
            // Android TV default UA lacks "Mobile" and contains TV device names that Adsterra filters out
            s.setUserAgentString(MODERN_MOBILE_UA);
        } else {
            String ua = s.getUserAgentString();
            if (ua == null || !ua.contains("Mobile")) {
                s.setUserAgentString(MODERN_MOBILE_UA);
            } else {
                ua = ua.replace("; wv)", ")").replace("; wv", "").replace(" Version/4.0", "");
                s.setUserAgentString(ua);
            }
        }

        // Strip "X-Requested-With: com.example.onyxtube" header when supported
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, Collections.emptySet());
            }
        } catch (Throwable ignored) { }

        // Inject Chrome globals before page scripts execute (when supported; fallback also runs onPageStarted)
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

    /**
     * Ensures ad WebViews bypass Cloudflare WARP immediately without EVER stalling on Warp.State.CONNECTING.
     * Includes a 350ms safety kick in case older Android TV ProxyController delays its callback.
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
            main.postDelayed(once, 350);
        } else {
            main.post(once);
        }
    }
}
