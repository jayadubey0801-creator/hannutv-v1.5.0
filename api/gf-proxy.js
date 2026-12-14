export const config = {
  runtime: "edge",
};

const BLOCKED_AD_RX = /(savantwaxwing|inkvm\.com|videom-din|rajabets|popads|popcash|onclicka|acscdn|exoclick|juicyads|trafficjunky|propellerads|hilltopads|admaven|monetag|omg10\.com|1xbet|bet365|vidnest\.fun|doubleclick|googlesyndication|googleadservices|histats|mc\.yandex|highrevenueformat|highperformanceformat|effectivegatecpm|profitableratecpm|topcreativeformat|bancadeltempoidea|adsterra|chaturbate|stripchat|bongacams|livejasmin|exosrv|tsyndicate|realsrv|a-ads|adskeeper|mgid|taboola|outbrain|clickadu|onclkds|pemsrv|magsrv|1win|melbet|mostbet|parimatch|parimatchs-casinos|betway|fairplay|4rabet|10cric|lotus365|indibet|pinup|pin-up|linebet|megapari|22bet|adcash|evadav|galaksion|adspyglass)/i;

export default async function handler(req) {
  if (req.method === "OPTIONS") {
    return new Response(null, {
      status: 204,
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "GET, POST, HEAD, OPTIONS",
        "Access-Control-Allow-Headers": "Content-Type, Range, Accept, Authorization"
      }
    });
  }

  const url = new URL(req.url);
  const rawU = (url.searchParams.get("u") || "").trim();
  const rawP = (url.searchParams.get("p") || "").trim();

  let target = "";
  if (rawU && /^https?:\/\//i.test(rawU)) {
    target = rawU;
  } else if (rawP && rawP.startsWith("/")) {
    const extras = new URLSearchParams();
    for (const [k, v] of url.searchParams.entries()) {
      if (k === "p" || k === "u") continue;
      extras.append(k, v);
    }
    const qs = extras.toString();
    const sep = rawP.includes("?") ? "&" : "?";
    target = "https://ghostflix.cx" + rawP + (qs ? sep + qs : "");
  } else {
    return new Response("Missing target", { status: 400 });
  }

  if (BLOCKED_AD_RX.test(target)) {
    return new Response("/* HANNUTV Edge AI Shield: blocked ad */", {
      status: 200,
      headers: { "Content-Type": "application/javascript; charset=utf-8", "Access-Control-Allow-Origin": "*" }
    });
  }

  try {
    const clientIp = (req.headers.get("x-forwarded-for") || "").split(",")[0].trim();
    const hdrs = {
      "User-Agent": req.headers.get("user-agent") || "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36",
      "Accept": req.headers.get("accept") || "*/*",
      "Accept-Language": "en-IN,en-US;q=0.9,en;q=0.8",
      "Referer": "https://ghostflix.cx/",
      "Origin": "https://ghostflix.cx",
      "Cookie": "ads=false; adsEnabled=false; showAds=false; gf_ads=0; adFree=true"
    };
    if (clientIp) hdrs["X-Forwarded-For"] = clientIp;
    const rng = req.headers.get("range");
    if (rng) hdrs["Range"] = rng;
    const reqCt = req.headers.get("content-type");
    if (reqCt) hdrs["Content-Type"] = reqCt;

    const fetchOpts = {
      method: req.method === "POST" ? "POST" : (req.method === "HEAD" ? "HEAD" : "GET"),
      redirect: "follow",
      headers: hdrs
    };
    if (req.method === "POST") {
      fetchOpts.body = await req.arrayBuffer();
    }

    const upstream = await fetch(target, fetchOpts);
    const outHdrs = new Headers(upstream.headers);
    outHdrs.delete("X-Frame-Options");
    outHdrs.delete("x-frame-options");
    outHdrs.delete("Content-Security-Policy");
    outHdrs.delete("content-security-policy");
    outHdrs.set("Access-Control-Allow-Origin", "*");

    const ct = outHdrs.get("content-type") || "application/octet-stream";
    if (ct.includes("javascript") || ct.includes("css") || ct.includes("font") || ct.includes("image")) {
      outHdrs.set("Cache-Control", "public, max-age=3600, s-maxage=3600");
    } else {
      outHdrs.set("Cache-Control", "no-store");
    }

    return new Response(req.method === "HEAD" ? null : upstream.body, {
      status: upstream.status,
      headers: outHdrs
    });
  } catch (err) {
    return new Response("Proxy error", { status: 502, headers: { "Access-Control-Allow-Origin": "*" } });
  }
}
