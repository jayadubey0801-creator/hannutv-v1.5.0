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

/** Clean 320x50 Adsterra banner view: routes direct (bypasses WARP), keeps iframe redirects alive, opens user taps in browser. */
final class AdsterraBanner {
    static final String KEY = "a39df283f6ad10c34e229e5715bceff5";

    private static final String HTML = "<!DOCTYPE html><html><head>"
        + "<meta charset='utf-8'/>"
        + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'/>"
        + "<style>html,body{margin:0;padding:0;width:100%;height:100%;background:transparent;overflow:hidden;display:flex;align-items:center;justify-content:center;}</style>"
        + "</head><body>"
        + "<script type='text/javascript'>"
        + "atOptions={'key':'" + KEY + "','format':'iframe','height':50,'width':320,'params':{}};"
        + "</script>"
        + "<script type='text/javascript' src='https://www.highperformanceformat.com/" + KEY + "/invoke.js'></script>"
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
            s.setLoadWithOverviewMode(true);
            s.setUseWideViewPort(true);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            s.setUserAgentString(s.getUserAgentString().replace("; wv", "").replace(" Version/4.0", ""));
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);

            wv.setWebChromeClient(new WebChromeClient());
            wv.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    // CRITICAL: never block Adsterra's own iframe/script redirects; only open external browser on actual user tap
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

            Runnable load = () -> {
                try {
                    wv.onResume();
                    wv.resumeTimers();
                    wv.loadDataWithBaseURL("https://hannutv.blogspot.com/", HTML, "text/html", "UTF-8", null);
                } catch (Throwable ignored) { }
            };

            // Route WebView direct (bypass Cloudflare WARP) so Adsterra doesn't serve blank ads to WARP proxy IPs
            if (WebActivity.active == null) {
                Warp.whenSettled(() -> {
                    if (WebActivity.active == null) Warp.route(false, load);
                    else load.run();
                });
            } else {
                load.run();
            }
        } catch (Throwable ignored) { }

        return wrap;
    }
}
