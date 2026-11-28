package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

final class AdsterraBanner {
    static final String HTML = "<!DOCTYPE html><html><head>"
        + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no\">"
        + "<style>html,body{margin:0;padding:0;background:transparent;display:flex;justify-content:center;align-items:center;height:100%;overflow:hidden;}</style>"
        + "</head><body>"
        + "<script type=\"text/javascript\">"
        + "atOptions={'key':'a39df283f6ad10c34e229e5715bceff5','format':'iframe','height':50,'width':320,'params':{}};"
        + "</script>"
        + "<script type=\"text/javascript\" src=\"https://www.highrevenueformat.com/a39df283f6ad10c34e229e5715bceff5/invoke.js\"></script>"
        + "</body></html>";

    static FrameLayout create(Context c) {
        FrameLayout box = new FrameLayout(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Home.dp(c, 58));
        lp.topMargin = Home.dp(c, 10);
        lp.bottomMargin = Home.dp(c, 10);
        box.setLayoutParams(lp);
        box.setBackground(Home.rounded(Home.CARD, Home.dp(c, 10)));
        box.setFocusable(false);
        box.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        WebView w = new WebView(c.getApplicationContext());
        w.setBackgroundColor(Color.TRANSPARENT);
        w.setFocusable(false);
        w.setVerticalScrollBarEnabled(false);
        w.setHorizontalScrollBarEnabled(false);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        w.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (u.startsWith("http") && !u.contains("highrevenueformat.com")) {
                    try {
                        c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Exception ignored) { }
                    return true;
                }
                return false;
            }
        });
        w.loadDataWithBaseURL("https://www.highrevenueformat.com/", HTML, "text/html", "UTF-8", null);
        box.addView(w, new FrameLayout.LayoutParams(Home.dp(c, 324), Home.dp(c, 54), Gravity.CENTER));
        return box;
    }
}