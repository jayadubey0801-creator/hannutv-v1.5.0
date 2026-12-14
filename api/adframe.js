export const config = {
  runtime: "edge",
};

export default async function handler(req) {
  if (req.method === "OPTIONS") {
    return new Response(null, {
      status: 204,
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "GET, OPTIONS"
      }
    });
  }

  const reqUrl = new URL(req.url);
  const target = (reqUrl.searchParams.get("url") || "").trim();
  if (!/^https?:\/\//i.test(target)) {
    return new Response("Invalid ad URL", { status: 400, headers: { "Access-Control-Allow-Origin": "*" } });
  }

  const selfOrigin = reqUrl.origin;
  const clientIp = (req.headers.get("x-forwarded-for") || "").split(",")[0].trim();
  const userUa = req.headers.get("user-agent") || "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36";

  try {
    let url = target;
    let upstream = null;
    let html = "";
    let ct = "text/html; charset=utf-8";

    // Follow up to 6 HTTP + meta-refresh + inline JS redirect hops using the user's real mobile IP & UA!
    for (let hop = 0; hop < 6; hop++) {
      const hdrs = {
        "User-Agent": userUa,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "en-IN,en-US;q=0.9,en;q=0.8",
        "Referer": "https://hannutv.blogspot.com/"
      };
      if (clientIp) hdrs["X-Forwarded-For"] = clientIp;

      upstream = await fetch(url, { redirect: "follow", headers: hdrs });
      url = upstream.url || url;
      ct = upstream.headers.get("content-type") || "text/html; charset=utf-8";
      if (!ct.includes("text/html")) break;
      html = await upstream.text();

      const metaRedir = html.match(/<meta[^>]+http-equiv=["']?refresh["']?[^>]+url=([^"'\s>]+)/i);
      if (metaRedir && metaRedir[1]) {
        try {
          const nextUrl = new URL(metaRedir[1].replace(/['"]/g, ""), url).href;
          if (nextUrl !== url && /^https?:\/\//i.test(nextUrl)) { url = nextUrl; continue; }
        } catch {}
      }
      const jsRedir = html.match(/(?:window\.location(?:\.href)?|self\.location(?:\.href)?|top\.location(?:\.href)?|location\.replace|location\.assign)\s*(?:=|\()\s*["'](https?:\/\/[^"']+)["']/i);
      if (jsRedir && jsRedir[1] && jsRedir[1] !== url && html.length < 18000) {
        url = jsRedir[1]; continue;
      }
      break;
    }

    if (ct.includes("text/html")) {
      // Strip frame-busting CSP/X-Frame-Options & prevent top-level breakout
      html = html.replace(/<meta[^>]+http-equiv=["']?Content-Security-Policy["']?[^>]*>/gi, "");
      html = html.replace(/<meta[^>]+http-equiv=["']?X-Frame-Options["']?[^>]*>/gi, "");
      html = html.replace(/\b(?:top|parent)\.location\b/g, "self.location");

      // Keep any remaining meta-refresh inside /api/adframe so X-Frame-Options never kills it
      html = html.replace(/(<meta[^>]+http-equiv=["']?refresh["']?[^>]+url=)(["']?)(https?:\/\/[^"'\s>]+)\2/gi, (m, pre, q, u) => {
        return `${pre}${q}${selfOrigin}/api/adframe?url=${encodeURIComponent(u)}${q}`;
      });

      const verifierScript = `<style>html,body{margin:0;padding:0;width:100%;max-width:100vw;min-height:100dvh;overflow-x:hidden;}</style>`
        + `<script>(function(){try{window.onbeforeunload=null;}catch(e){}
        var sent=false;
        function verifyRealAd(){
          if(sent)return;
          try{
            var txt=((document.body&&document.body.innerText)||"").trim();
            var low=txt.toLowerCase();
            if(low.indexOf("information center")>=0 && low.indexOf("about this resource")>=0) return;
            if(low.indexOf("404 not found")>=0 || low.indexOf("access denied")>=0 || low.indexOf("just a moment")>=0) return;
            var visMedia=0;
            var els=document.querySelectorAll("img,video,canvas,svg,button,a,iframe");
            for(var i=0;i<els.length;i++){
              var r=els[i].getBoundingClientRect();
              if(r.width>35 && r.height>20){ visMedia++; break; }
            }
            if(txt.length>20 || visMedia>0){
              sent=true;
              window.parent.postMessage({type:"HTV_FULL_AD_LOADED"}, "*");
            }
          }catch(e){}
        }
        var iv=setInterval(function(){ verifyRealAd(); if(sent) clearInterval(iv); }, 250);
        setTimeout(verifyRealAd, 350);
        })();<\/script>`;

      const baseTag = `<base href="${url.replace(/"/g, "&quot;")}" target="_blank">`;
      if (/<head[^>]*>/i.test(html)) {
        html = html.replace(/<head[^>]*>/i, m => m + baseTag + verifierScript);
      } else {
        html = `<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">${baseTag}${verifierScript}</head><body>${html}</body></html>`;
      }

      return new Response(html, {
        status: 200,
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          "Access-Control-Allow-Origin": "*",
          "Cache-Control": "no-store, no-cache, must-revalidate"
        }
      });
    }

    const outHdrs = new Headers(upstream.headers);
    outHdrs.delete("X-Frame-Options");
    outHdrs.delete("Content-Security-Policy");
    outHdrs.set("Access-Control-Allow-Origin", "*");
    outHdrs.set("Cache-Control", "no-store");
    return new Response(upstream.body, { status: upstream.status, headers: outHdrs });
  } catch (err) {
    return new Response("Ad upstream unavailable", {
      status: 502,
      headers: { "Access-Control-Allow-Origin": "*" }
    });
  }
}
