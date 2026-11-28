package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Clean 320x50 Adsterra Anti-Adblock Banner for Home, Tabs, TitleActivity and AdActivity fallback. */
final class AdsterraBanner {
    static final String KEY = "a39df283f6ad10c34e229e5715bceff5";
    static final String SCRIPT_SRC = "https://bancadeltempoidea.org/22/a39df283f6ad10c34e229e5715bceff5";
    static final String BASE_URL = "https://hannutv.blogspot.com/";

    private static final String HTML = "<!DOCTYPE html><html><head>"
        + "<meta charset=\"utf-8\"/>"
        + "<meta name=\"viewport\" content=\"width=320,initial-scale=1,maximum-scale=1,user-scalable=no\"/>"
        + "<style>html,body{margin:0;padding:0;width:320px;height:50px;background:transparent;overflow:hidden;display:flex;align-items:center;justify-content:center;}</style>"
        + "</head><body>"
        + "<script>"
        + "atOptions = {"
        + "'key' : '" + KEY + "',"
        + "'format' : 'iframe',"
        + "'height' : 50,"
        + "'width' : 320,"
        + "'params' : {}"
        + "};"
        + "</script>"
        + "<script data-cfasync=\"false\" src=\"" + SCRIPT_SRC + "\"></script>"
        + "</body></html>";

    static View create(Context ctx) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.setMargins(0, Home.dp(ctx, 10), 0, Home.dp(ctx, 10));
        wrap.setLayoutParams(wlp);

        FrameLayout box = new FrameLayout(ctx);
        box.setBackground(Home.rounded(Home.CARD, Home.dp(ctx, 10)));
        box.setClipToOutline(true);
        wrap.addView(box, new LinearLayout.LayoutParams(Home.dp(ctx, 326), Home.dp(ctx, 56)));

        TextView label = new TextView(ctx);
        label.setText("HANNUTV Sponsored");
        label.setTextColor(Home.MUTED);
        label.setTextSize(11);
        label.setGravity(Gravity.CENTER);
        box.addView(label, new FrameLayout.LayoutParams(-1, -1));

        try {
            WebView wv = new WebView(ctx);
            wv.setBackgroundColor(Color.TRANSPARENT);
            wv.setVerticalScrollBarEnabled(false);
            wv.setHorizontalScrollBarEnabled(false);
            wv.setFocusable(false);
            wv.setFocusableInTouchMode(false);
            wv.onResume();
            wv.resumeTimers();

            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setJavaScriptCanOpenWindowsAutomatically(true);
            s.setSupportMultipleWindows(false);
            s.setAllowContentAccess(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setLoadWithOverviewMode(false);
            s.setUseWideViewPort(false);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            s.setUserAgentString(s.getUserAgentString().replace("; wv", "").replace(" Version/4.0", ""));
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);

            wv.setWebChromeClient(new WebChromeClient());
            wv.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    // Only open external browser when the user physically taps the banner
                    if (!r.hasGesture()) return false;
                    String u = r.getUrl().toString();
                    if (u.startsWith("http")) {
                        try {
                            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            ctx.startActivity(i);
                        } catch (Exception ignored) { }
                        return true;
                    }
                    return false;
                }
            });

            box.addView(wv, new FrameLayout.LayoutParams(Home.dp(ctx, 320), Home.dp(ctx, 50), Gravity.CENTER));
            wv.loadDataWithBaseURL(BASE_URL, HTML, "text/html", "UTF-8", null);
        } catch (Throwable ignored) { }

        return wrap;
    }
}
