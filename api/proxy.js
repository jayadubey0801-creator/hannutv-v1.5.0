export const config = {
  runtime: "edge",
};

const BLOCKED_HOSTS = [
  "savantwaxwing", "inkvm.com", "videom-din.site", "rajabets", "popads.net", "popcash.net",
  "onclicka", "acscdn.com", "exoclick", "juicyads", "trafficjunky", "vidnest.fun",
  "propellerads", "hilltopads", "adsterra", "doubleclick.net", "1xbet", "bet365"
];

const ANTI_POPUP_SCRIPT = `<script>
(function(){
  try {
    window.open = function(){ return null; };
    Object.defineProperty(window, 'open', { value: function(){ return null; }, writable: false });
  } catch(e){}
  const bad = ${JSON.stringify(BLOCKED_HOSTS)};
  document.addEventListener('click', function(ev){
    let a = ev.target && ev.target.closest ? ev.target.closest('a') : null;
    if (a && a.href) {
      const h = a.href.toLowerCase();
      if (bad.some(b => h.includes(b)) || a.target === '_blank') {
        ev.preventDefault(); ev.stopImmediatePropagation(); return false;
      }
    }
  }, true);
})();
</script>`;

export default async function handler(req) {
  if (req.method === "OPTIONS") {
    return new Response(null, {
      status: 204,
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "GET, POST, OPTIONS"
      }
    });
  }

  const reqUrl = new URL(req.url);
  const target = (reqUrl.searchParams.get("stream") || reqUrl.searchParams.get("url") || "").trim();
  if (!target || !/^https?:\/\//i.test(target)) {
    return new Response("HANNUTV Advanced Proxy is Live!", {
      status: 200,
      headers: { "Content-Type": "text/plain; charset=utf-8", "Access-Control-Allow-Origin": "*" }
    });
  }

  const isDl = reqUrl.searchParams.get("dl") === "1";
  const dlName = (reqUrl.searchParams.get("name") || "HANNUTV_Video.mp4").replace(/[^a-zA-Z0-9._ -]/g, "_");

  try {
    const u = new URL(target);
    const upstream = await fetch(target, {
      redirect: "follow",
      headers: {
        "User-Agent": req.headers.get("user-agent") || "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
        "Referer": u.origin + "/",
        "Origin": u.origin,
        "Accept": "*/*"
      }
    });

    const outHdrs = new Headers(upstream.headers);
    outHdrs.delete("X-Frame-Options");
    outHdrs.delete("x-frame-options");
    outHdrs.delete("Content-Security-Policy");
    outHdrs.delete("content-security-policy");
    outHdrs.set("Access-Control-Allow-Origin", "*");
    outHdrs.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");

    const ct = outHdrs.get("content-type") || "application/octet-stream";

    if (isDl) {
      outHdrs.set("Content-Disposition", `attachment; filename="${dlName}"`);
      return new Response(upstream.body, { status: upstream.status, headers: outHdrs });
    }

    if (ct.includes("text/html") && reqUrl.searchParams.get("url")) {
      let html = await upstream.text();
      for (const h of BLOCKED_HOSTS) {
        const rx = new RegExp(`<script[^>]+${h.replace(/\./g, "\\.")}[^>]*>[\\s\\S]*?<\\/script>`, "gi");
        html = html.replace(rx, "");
      }
      const baseTag = `<base href="${u.origin}/">`;
      html = /<head[^>]*>/i.test(html)
        ? html.replace(/<head[^>]*>/i, m => m + baseTag + ANTI_POPUP_SCRIPT)
        : (baseTag + ANTI_POPUP_SCRIPT + html);
      outHdrs.set("Content-Type", "text/html; charset=utf-8");
      outHdrs.set("Cache-Control", "no-store");
      return new Response(html, { status: upstream.status, headers: outHdrs });
    }

    return new Response(upstream.body, { status: upstream.status, statusText: upstream.statusText, headers: outHdrs });
  } catch (err) {
    return new Response("Proxy Error: " + String(err && err.message || err), {
      status: 500,
      headers: { "Access-Control-Allow-Origin": "*" }
    });
  }
}
