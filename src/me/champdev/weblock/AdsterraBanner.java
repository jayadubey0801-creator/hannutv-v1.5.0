package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Message;
import android.view.Gravity;
import android.view.View;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * High-Fill 320x50 Adsterra Banner engineered for BOTH Android Mobile & Android TV:
 * - Uses proven highrevenueformat.com invoke.js primary with fast 1.6s + 3.2s multi-CDN fallbacks
 * - Survives transient detach/reattach (TitleActivity.build() redraws) without destroying the WebView!
 * - Avoids clipToOutline & transparent WebView on Android TV (prevents Mali/Amlogic blank surface bug)
 */
final class AdsterraBanner {
    static final String KEY = "a39df283f6ad10c34e229e5715bceff5";
    static final String PRIMARY_SRC = "https://www.highrevenueformat.com/" + KEY + "/invoke.js";
    static final String FALLBACK_1 = "https://www.highperformanceformat.com/" + KEY + "/invoke.js";
    static final String FALLBACK_2 = "https://bancadeltempoidea.org/22/" + KEY;
    static final String BASE_URL = "https://hannutv.blogspot.com/";

    private static final String HTML = "<!DOCTYPE html><html><head>"
        + "<meta charset=\"utf-8\"/>"
        + "<meta name=\"viewport\" content=\"width=320,initial-scale=1.0,maximum-scale=1.0,user-scalable=no\"/>"
        + "<style>"
        + "html,body{margin:0;padding:0;width:320px;height:50px;background:#1A1721;overflow:hidden;text-align:center;}"
        + "#slot{width:320px;height:50px;margin:0 auto;overflow:hidden;position:relative;}"
        + "iframe,img,ins,a{max-width:320px!important;max-height:50px!important;border:0!important;}"
        + "</style>"
        + "</head><body>"
        + "<div id=\"slot\">"
        + "<script type=\"text/javascript\">"
        + "atOptions={'key':'" + KEY + "','format':'iframe','height':50,'width':320,'params':{}};"
        + "</script>"
        + "<script type=\"text/javascript\" src=\"" + PRIMARY_SRC + "\" onerror=\"window.__fb&&window.__fb(1)\"></script>"
        + "</div>"
        + "<script>"
        + "window.__fbStep=0;"
        + "function __hasAd(){return !!document.querySelector('iframe,img,a,ins,object,embed');}"
        + "window.__fb=function(n){"
        + "  if(__hasAd()||window.__fbStep>=n)return; window.__fbStep=n;"
        + "  var s=document.createElement('script'); s.type='text/javascript';"
        + "  s.src=(n===1)?'" + FALLBACK_1 + "':'" + FALLBACK_2 + "';"
        + "  if(n===1)s.onerror=function(){window.__fb(2);};"
        + "  (document.getElementById('slot')||document.body).appendChild(s);"
        + "};"
        + "setTimeout(function(){if(!__hasAd())window.__fb(1);},1800);"
        + "setTimeout(function(){if(!__hasAd())window.__fb(2);},3800);"
        + "</script>"
        + "</body></html>";

    static View create(Context ctx) {
        return create(ctx, null);
    }

    static View create(Context ctx, Runnable onAdLoaded) {
        if (!HannuConfig.bannersEnabled()) {
            View empty = new View(ctx);
            empty.setVisibility(View.GONE);
            empty.setLayoutParams(new LinearLayout.LayoutParams(0, 0));
            return empty;
        }
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setFocusable(false);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.setMargins(0, Home.dp(ctx, 10), 0, Home.dp(ctx, 10));
        wrap.setLayoutParams(wlp);

        FrameLayout box = new FrameLayout(ctx);
        box.setBackground(Home.rounded(Home.CARD, Home.dp(ctx, App.tv ? 4 : 10)));
        if (!App.tv) box.setClipToOutline(true);
        box.setFocusable(false);
        wrap.addView(box, new LinearLayout.LayoutParams(Home.dp(ctx, 326), Home.dp(ctx, 56)));

        final boolean[] notified = {false};
        final boolean[] loaded = {false};

        TextView label = new TextView(ctx);
        label.setText("HANNUTV Sponsored");
        label.setTextColor(Home.MUTED);
        label.setTextSize(11);
        label.setGravity(Gravity.CENTER);
        label.setBackgroundColor(Home.CARD);

        try {
            WebView wv = new WebView(ctx);
            wv.setBackgroundColor(Home.CARD);
            wv.setVisibility(View.VISIBLE);
            wv.setVerticalScrollBarEnabled(false);
            wv.setHorizontalScrollBarEnabled(false);
            wv.setFocusable(false);
            wv.setFocusableInTouchMode(false);
            AdWebHelper.configureChromeLike(wv, true);

            WebSettings s = wv.getSettings();
            s.setUseWideViewPort(false);
            s.setLoadWithOverviewMode(false);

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
                        @Override public void onPageStarted(WebView v, String url, Bitmap fav) {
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

                @Override public void onPageStarted(WebView v, String url, Bitmap favicon) {
                    AdWebHelper.injectShimFallback(v);
                }

                @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                    if (App.tv) handler.proceed();
                    else super.onReceivedSslError(view, handler, error);
                }

                @Override public void onPageFinished(WebView v, String url) {
                    Runnable checkRender = new Runnable() {
                        int tries = 0;
                        @Override public void run() {
                            if (!v.isAttachedToWindow()) {
                                if (++tries < 20) App.main.postDelayed(this, 600);
                                return;
                            }
                            try {
                                v.evaluateJavascript(
                                    "(function(){"
                                    + "var els=document.querySelectorAll('iframe,img,ins,a,object,embed,canvas');"
                                    + "for(var i=0;i<els.length;i++){"
                                    + "  var r=els[i].getBoundingClientRect();"
                                    + "  if(r.width>=30&&r.height>=15) return 1;"
                                    + "}"
                                    + "var txt=((document.body&&document.body.innerText)||'').trim();"
                                    + "if(txt.length>15) return 1;"
                                    + "return 0;})()",
                                    res -> {
                                        if ("1".equals(res)) {
                                            label.setVisibility(View.GONE);
                                            v.invalidate();
                                            if (!notified[0] && onAdLoaded != null) {
                                                notified[0] = true;
                                                onAdLoaded.run();
                                            }
                                        } else if (++tries < 20) {
                                            App.main.postDelayed(this, 600);
                                        }
                                    });
                            } catch (Throwable ignored) { }
                        }
                    };
                    App.main.postDelayed(checkRender, 450);
                }
            });

            box.addView(wv, new FrameLayout.LayoutParams(Home.dp(ctx, 320), Home.dp(ctx, 50), Gravity.CENTER));
            box.addView(label, new FrameLayout.LayoutParams(Home.dp(ctx, 320), Home.dp(ctx, 50), Gravity.CENTER));

            // Deferred destroy: survives transient re-parenting during TitleActivity.build() redraws!
            final Runnable[] pendingDestroy = {null};
            wv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    if (pendingDestroy[0] != null) {
                        App.main.removeCallbacks(pendingDestroy[0]);
                        pendingDestroy[0] = null;
                    }
                    if (!loaded[0]) {
                        loaded[0] = true;
                        App.main.post(() -> {
                            if (!wv.isAttachedToWindow()) return;
                            try {
                                wv.onResume();
                                wv.resumeTimers();
                                wv.loadDataWithBaseURL(BASE_URL, HTML, "text/html", "UTF-8", null);
                            } catch (Throwable ignored) { }
                        });
                    }
                }
                @Override public void onViewDetachedFromWindow(View v) {
                    if (pendingDestroy[0] != null) App.main.removeCallbacks(pendingDestroy[0]);
                    pendingDestroy[0] = () -> {
                        if (wv.isAttachedToWindow()) return;
                        try {
                            wv.stopLoading();
                            wv.setWebViewClient(new WebViewClient());
                            wv.setWebChromeClient(null);
                            wv.destroy();
                        } catch (Throwable ignored) { }
                    };
                    App.main.postDelayed(pendingDestroy[0], 2500);
                }
            });
        } catch (Throwable ignored) {
            box.addView(label, new FrameLayout.LayoutParams(-1, -1));
        }

        return wrap;
    }
}
