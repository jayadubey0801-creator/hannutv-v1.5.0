package me.champdev.weblock;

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
 * Configures WebViews to look like genuine Android Chrome so Adsterra Smartlinks and Banners
 * are NOT flagged as in-app WebViews (which otherwise serve blank banners or "Information Center").
 */
final class AdWebHelper {
    static final String REFERER_URL = "https://hannutv.blogspot.com/";

    // Runs BEFORE any page script so Adsterra anti-fraud sees real Chrome globals instead of WebView defaults
    private static final String CHROME_SHIM = "(function(){"
        + "try{"
        + "if(!window.chrome){Object.defineProperty(window,'chrome',{value:{runtime:{},app:{isInstalled:false},csi:function(){return {};},loadTimes:function(){return {};}},writable:true,configurable:true});}"
        + "Object.defineProperty(navigator,'webdriver',{get:function(){return false;},configurable:true});"
        + "if(!navigator.languages||navigator.languages.length===0){Object.defineProperty(navigator,'languages',{get:function(){return ['en-IN','en-US','en','hi'];},configurable:true});}"
        + "}catch(e){}"
        + "})();";

    @SuppressWarnings("deprecation")
    static void configureChromeLike(WebView wv, boolean allowMultiWindow) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowContentAccess(true);
        s.setAllowFileAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(allowMultiWindow);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        // Strip "; wv" and "Version/4.0" from User-Agent so it matches genuine Chrome Mobile
        String ua = s.getUserAgentString();
        if (ua != null) {
            ua = ua.replace("; wv)", ")").replace("; wv", "").replace(" Version/4.0", "");
            s.setUserAgentString(ua);
        }

        // CRITICAL: Strip "X-Requested-With: com.example.onyxtube" header sent by Android WebView
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, Collections.emptySet());
            }
        } catch (Throwable ignored) { }

        // Inject window.chrome + navigator.webdriver=false before Adsterra scripts execute
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(wv, CHROME_SHIM, Collections.singleton("*"));
            }
        } catch (Throwable ignored) { }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);
    }

    static Map<String, String> refererHeaders() {
        Map<String, String> h = new HashMap<>();
        h.put("Referer", REFERER_URL);
        h.put("Accept-Language", "en-IN,en-US;q=0.9,en;q=0.8,hi;q=0.7");
        return h;
    }
}
