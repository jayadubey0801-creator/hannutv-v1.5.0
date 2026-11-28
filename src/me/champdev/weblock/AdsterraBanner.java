package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Message;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Clean 320x50 Adsterra Banner:
 * - Strips X-Requested-With & spoofs Chrome globals (AdWebHelper)
 * - Waits for Warp.route(false) so banner NEVER hits Cloudflare WARP proxy IP
 * - Primary: Anti-Adblock script (bancadeltempoidea.org)
 * - Auto-fallback (3.5s): standard invoke.js if primary fails to inject an iframe/img
 * - Fires optional onAdLoaded callback ONLY when an actual ad element is visibly rendered
 */
final class AdsterraBanner {
    static final String KEY = "a39df283f6ad10c34e229e5715bceff5";
    static final String PRIMARY_SRC = "https://bancadeltempoidea.org/22/a39df283f6ad10c34e229e5715bceff5";
    static final String FALLBACK_SRC = "https://www.highperformanceformat.com/" + KEY + "/invoke.js";
    static final String BASE_URL = "https://hannutv.blogspot.com/";

    private static final String HTML = "<!DOCTYPE html><html><head>"
        + "<meta charset=\"utf-8\"/>"
        + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no\"/>"
        + "<style>"
        + "html,body{margin:0;padding:0;width:100%;height:50px;background:#1A1721;overflow:hidden;text-align:center;}"
        + "#slot{width:320px;height:50px;margin:0 auto;overflow:hidden;position:relative;}"
        + "iframe,img{max-width:320px!important;max-height:50px!important;border:0!important;}"
        + "</style>"
        + "</head><body>"
        + "<div id=\"slot\">"
        + "<script type=\"text/javascript\">"
        + "atOptions={'key':'" + KEY + "','format':'iframe','height':50,'width':320,'params':{}};"
        + "</script>"
        + "<script data-cfasync=\"false\" src=\"" + PRIMARY_SRC + "\" onerror=\"window.__fb&&window.__fb()\"></script>"
        + "</div>"
        + "<script>"
        + "window.__fbDone=false;"
        + "window.__fb=function(){"
        + "  if(window.__fbDone)return; window.__fbDone=true;"
        + "  var s=document.createElement('script');"
        + "  s.type='text/javascript';"
        + "  s.src='" + FALLBACK_SRC + "';"
        + "  document.getElementById('slot').appendChild(s);"
        + "};"
        + "setTimeout(function(){"
        + "  var slot=document.getElementById('slot');"
        + "  if(slot && !slot.querySelector('iframe,img,a,ins')){window.__fb();}"
        + "},3500);"
        + "</script>"
        + "</body></html>";

    static View create(Context ctx) {
        return create(ctx, null);
    }

    static View create(Context ctx, Runnable onAdLoaded) {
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

        final boolean[] notified = {false};

        try {
            WebView wv = new WebView(ctx);
            wv.setBackgroundColor(Home.CARD);
            wv.setAlpha(0f);
            wv.setVerticalScrollBarEnabled(false);
            wv.setHorizontalScrollBarEnabled(false);
            wv.setFocusable(false);
            wv.setFocusableInTouchMode(false);
            AdWebHelper.configureChromeLike(wv, true);

            wv.setWebChromeClient(new WebChromeClient() {
                @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                    if (!isUserGesture) return false;
                    WebView probe = new WebView(ctx);
                    probe.setWebViewClient(new WebViewClient() {
                        boolean opened;
                        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                            openExternal(ctx, r.getUrl().toString());
                            return true;
                        }
                        @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                            openExternal(ctx, url);
                            v.stopLoading();
                        }
                        void openExternal(Context c, String url) {
                            if (opened || url == null || !url.startsWith("http")) return;
                            opened = true;
                            try {
                                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                c.startActivity(i);
                            } catch (Exception ignored) { }
                            App.main.post(() -> { try { probe.destroy(); } catch (Throwable ignored) { } });
                        }
                    });
                    ((WebView.WebViewTransport) resultMsg.obj).setWebView(probe);
                    resultMsg.sendToTarget();
                    return true;
                }
            });

            wv.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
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

                @Override public void onPageFinished(WebView v, String url) {
                    Runnable checkRender = new Runnable() {
                        int tries = 0;
                        @Override public void run() {
                            if (!v.isAttachedToWindow()) return;
                            v.evaluateJavascript(
                                "(function(){var s=document.getElementById('slot');if(!s)return 0;"
                                + "var els=s.querySelectorAll('iframe,img,ins,a');"
                                + "for(var i=0;i<els.length;i++){var r=els[i].getBoundingClientRect();if(r.width>=40&&r.height>=20)return 1;}"
                                + "return 0;})()",
                                res -> {
                                    if ("1".equals(res)) {
                                        v.setAlpha(1f);
                                        label.setVisibility(View.GONE);
                                        if (!notified[0] && onAdLoaded != null) {
                                            notified[0] = true;
                                            onAdLoaded.run();
                                        }
                                    } else if (++tries < 12) {
                                        v.postDelayed(this, 800);
                                    }
                                });
                        }
                    };
                    v.postDelayed(checkRender, 600);
                }
            });

            box.addView(wv, new FrameLayout.LayoutParams(Home.dp(ctx, 320), Home.dp(ctx, 50), Gravity.CENTER));

            wv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) { }
                @Override public void onViewDetachedFromWindow(View v) {
                    try {
                        wv.stopLoading();
                        wv.setWebViewClient(new WebViewClient());
                        wv.setWebChromeClient(null);
                        wv.destroy();
                    } catch (Throwable ignored) { }
                }
            });

            Runnable load = () -> {
                if (!wv.isAttachedToWindow()) return;
                try {
                    wv.onResume();
                    wv.resumeTimers();
                    wv.loadDataWithBaseURL(BASE_URL, HTML, "text/html", "UTF-8", null);
                } catch (Throwable ignored) { }
            };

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
