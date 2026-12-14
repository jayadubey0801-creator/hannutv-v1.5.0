export const config = {
  runtime: "edge",
};

const BLOCKED_AD_DOMAINS = [
  "parimatch", "parimatchs-casinos", "savantwaxwing", "inkvm.com", "videom-din", "rajabets",
  "popads.net", "popcash.net", "onclicka", "acscdn.com", "exoclick", "juicyads",
  "trafficjunky", "vidnest.fun", "propellerads", "hilltopads", "admaven", "1xbet",
  "bet365", "doubleclick.net", "googlesyndication.com", "googleadservices.com",
  "histats.com", "mc.yandex.ru", "monetag", "omg10.com", "effectivegatecpm",
  "profitableratecpm", "topcreativeformat", "adsterra", "highrevenueformat",
  "highperformanceformat", "bancadeltempoidea", "chaturbate", "stripchat", "bongacams",
  "livejasmin", "exosrv", "tsyndicate", "realsrv", "mgid.com", "adskeeper",
  "taboola", "outbrain", "a-ads.com", "ad-maven", "popunder", "clickadu",
  "pushame", "alwingulla", "onclkds", "pemsrv", "magsrv", "betway", "1win",
  "melbet", "mostbet", "stake.com", "bc.game", "dafabet", "fairplay", "4rabet",
  "10cric", "lotus365", "reddyanna", "mahadevbook", "indibet", "bluechip",
  "pin-up", "pinup", "linebet", "megapari", "22bet", "batterybet", "jungleerummy",
  "rummycircle", "dream11", "mpl.live", "zupee", "winzo", "adcash", "evadav",
  "richads", "galaksion", "pushground", "zeropark", "adspyglass", "mobox"
];

function buildDeepGhostflixGuard(proxyOrigin) {
  return `<style id="htv-deep-player-css">
  html, body, #__next, main {
    margin: 0 !important;
    padding: 0 !important;
    background: #000000 !important;
    width: 100% !important;
    height: 100% !important;
    max-width: 100% !important;
    max-height: 100% !important;
    overflow: hidden !important;
    border: 0 !important;
    outline: 0 !important;
    scrollbar-width: none !important;
    -webkit-overflow-scrolling: auto !important;
  }
  *::-webkit-scrollbar {
    display: none !important;
    width: 0 !important;
    height: 0 !important;
  }
  /* Eliminate white borders, outlines, rounded cards & padding inside GhostFlix player wrapper */
  #__next > div, main > div {
    margin: 0 !important;
    padding: 0 !important;
    border: 0 !important;
    outline: 0 !important;
    border-radius: 0 !important;
    box-shadow: none !important;
    background: #000000 !important;
    width: 100% !important;
    height: 100% !important;
  }
  /* Hide GhostFlix backup-link modal, ad banners, stickers, promo overlays, footers & Ads toggle */
  header, nav, [role="navigation"], footer, [class*="footer"], [class*="navbar"], [class*="ad-"], [id*="ad-"], [class*="banner"],
  [class*="sticker"], [class*="promo"], [class*="popup"],
  a[href*="ghostflix.top"], a[href*="parimatch"], a[href*="savantwaxwing"],
  a[href*="inkvm"], a[href*="rajabets"], a[href*="1xbet"], a[href*="bet365"],
  a[href*="vidnest"], a[href*="1win"], a[href*="melbet"], a[href*="4rabet"] {
    display: none !important;
    pointer-events: none !important;
    visibility: hidden !important;
    opacity: 0 !important;
  }
  /* Keep active video iframe / HTML5 video locked 100% x 100% edge-to-edge (iOS Safari safe!) */
  iframe, video {
    width: 100% !important;
    height: 100% !important;
    max-width: 100% !important;
    max-height: 100% !important;
    border: 0 !important;
    outline: 0 !important;
    border-radius: 0 !important;
    box-shadow: none !important;
    background: #000000 !important;
  }
  body.htv-stage-locked iframe[data-htv-main-player="1"],
  body.htv-stage-locked video[data-htv-main-player="1"] {
    position: fixed !important;
    inset: 0 !important;
    top: 0 !important;
    left: 0 !important;
    right: 0 !important;
    bottom: 0 !important;
    width: 100% !important;
    height: 100% !important;
    z-index: 9999 !important;
    margin: 0 !important;
    padding: 0 !important;
    border: 0 !important;
    outline: 0 !important;
    background: #000000 !important;
  }
</style>
<script>
(function(){
  var ORIGIN = ${JSON.stringify(proxyOrigin)};
  var BAD = ${JSON.stringify(BLOCKED_AD_DOMAINS)};
  var blockedCount = 0;

  function isBadUrl(u) {
    if (!u) return false;
    var s = String(u).toLowerCase();
    for (var i = 0; i < BAD.length; i++) {
      if (s.indexOf(BAD[i]) !== -1) return true;
    }
    return false;
  }

  function notifyParent(type, detail) {
    try { window.parent.postMessage({ type: type, detail: detail || "" }, "*"); } catch (e) {}
  }

  // 1. PERMANENT BACKGROUND GHOSTFLIX "Ads = OFF" LOCK (Cookie + localStorage + sessionStorage + JSON scrub!)
  var ADS_OFF_KEY_RX = /(^|[_-])(ads|ad_?enabled|show_?ads|enable_?ads|popups?|ad_?mode|ad_?toggle|monetiz)/i;
  var ADS_FREE_KEY_RX = /(ad_?free|no_?ads|disable_?ads|hide_?ads)/i;
  var PRESET_OFF = [
    "ads", "adsEnabled", "ads_enabled", "showAds", "show_ads", "enableAds",
    "ghostflix_ads", "ghostflix-ads", "gf_ads", "adMode", "popups", "popupsEnabled",
    "player_ads", "useAds", "withAds", "ghostflix_ads_enabled", "ghostflixAds", "ads_toggle", "enable_ads", "ad_enabled"
  ];
  var PRESET_FREE = ["adFree", "ad_free", "noAds", "disableAds", "hideAds"];

  function scrubJsonAds(val) {
    if (typeof val !== "string" || val.indexOf("{") === -1) return val;
    try {
      var obj = JSON.parse(val);
      if (obj && typeof obj === "object") {
        var changed = false;
        Object.keys(obj).forEach(function(k) {
          if (ADS_OFF_KEY_RX.test(k) && obj[k] !== false) { obj[k] = false; changed = true; }
          if (ADS_FREE_KEY_RX.test(k) && obj[k] !== true) { obj[k] = true; changed = true; }
        });
        if (changed) return JSON.stringify(obj);
      }
    } catch (e) {}
    return val;
  }

  try {
    document.cookie = "ads=false; path=/; max-age=31536000";
    document.cookie = "adsEnabled=false; path=/; max-age=31536000";
    document.cookie = "showAds=false; path=/; max-age=31536000";
    document.cookie = "adFree=true; path=/; max-age=31536000";
    for (var k = 0; k < PRESET_OFF.length; k++) {
      localStorage.setItem(PRESET_OFF[k], "false");
      sessionStorage.setItem(PRESET_OFF[k], "false");
    }
    for (var f = 0; f < PRESET_FREE.length; f++) {
      localStorage.setItem(PRESET_FREE[f], "true");
      sessionStorage.setItem(PRESET_FREE[f], "true");
    }
    var origSet = Storage.prototype.setItem;
    var origGet = Storage.prototype.getItem;
    Storage.prototype.setItem = function(key, val) {
      var ks = String(key || "");
      if (ADS_OFF_KEY_RX.test(ks)) return origSet.call(this, key, "false");
      if (ADS_FREE_KEY_RX.test(ks)) return origSet.call(this, key, "true");
      return origSet.call(this, key, scrubJsonAds(val));
    };
    Storage.prototype.getItem = function(key) {
      var ks = String(key || "");
      if (ADS_OFF_KEY_RX.test(ks)) return "false";
      if (ADS_FREE_KEY_RX.test(ks)) return "true";
      return scrubJsonAds(origGet.call(this, key));
    };
  } catch (e) {}

  // 2. 0.000s DEEP AI POPUP, POPUNDER & REDIRECT KILLER (NO HTML5 SANDBOX NEEDED!)
  var dummyWin = {
    closed: true,
    close: function(){}, focus: function(){}, blur: function(){},
    postMessage: function(){},
    document: { write: function(){}, close: function(){}, open: function(){} },
    location: { href: "about:blank", assign: function(){}, replace: function(){} }
  };
  try {
    window.open = function(u) {
      blockedCount++;
      notifyParent("HTV_AI_POPUP_BLOCKED", u || "window.open");
      return dummyWin;
    };
    Object.defineProperty(window, "open", {
      value: function(u){ blockedCount++; notifyParent("HTV_AI_POPUP_BLOCKED", u || "window.open"); return dummyWin; },
      writable: false, configurable: false
    });
  } catch (e) {}

  try {
    var origAnchorClick = HTMLAnchorElement.prototype.click;
    HTMLAnchorElement.prototype.click = function() {
      var h = this.href || "";
      if (isBadUrl(h) || this.target === "_blank" || (h && h.indexOf(ORIGIN) !== 0 && h.indexOf("ghostflix") === -1)) {
        blockedCount++;
        notifyParent("HTV_AI_POPUP_BLOCKED", h || "anchor.click");
        return;
      }
      return origAnchorClick.apply(this, arguments);
    };
  } catch (e) {}
  try {
    var origFormSubmit = HTMLFormElement.prototype.submit;
    HTMLFormElement.prototype.submit = function() {
      if (this.target === "_blank" || isBadUrl(this.action)) {
        blockedCount++;
        notifyParent("HTV_AI_POPUP_BLOCKED", this.action || "form.submit");
        return;
      }
      return origFormSubmit.apply(this, arguments);
    };
  } catch (e) {}

  try {
    var oPush = history.pushState, oRep = history.replaceState;
    history.pushState = function(s, t, u) { try { return oPush.call(this, s, t, u); } catch (e) {} };
    history.replaceState = function(s, t, u) { try { return oRep.call(this, s, t, u); } catch (e) {} };
  } catch (e) {}

  // 3. SAME-ORIGIN FETCH, XHR & BEACON RELAY FOR GHOSTFLIX API CALLS
  function rewriteGhostUrl(u) {
    if (!u || typeof u !== "string") return u;
    if (isBadUrl(u)) {
      blockedCount++;
      notifyParent("HTV_AI_POPUP_BLOCKED", u);
      return "data:text/javascript,";
    }
    if (u.indexOf("/api/gf-proxy") !== -1) return u;
    if (u.indexOf("https://ghostflix.cx/") === 0 || u.indexOf("http://ghostflix.cx/") === 0) {
      return ORIGIN + "/api/gf-proxy?u=" + encodeURIComponent(u);
    }
    if (u.indexOf("/_next/") === 0 || u.indexOf("/assets/") === 0 || u.indexOf("/images/") === 0) {
      return ORIGIN + "/api/gf-proxy?p=" + encodeURIComponent(u);
    }
    if (u.indexOf("/api/") === 0 && u.indexOf("/api/gf-") !== 0 && u.indexOf("/api/ghostflix") !== 0 && u.indexOf("/api/tmdb") !== 0 && u.indexOf("/api/adframe") !== 0 && u.indexOf("/api/proxy") !== 0) {
      return ORIGIN + "/api/gf-proxy?p=" + encodeURIComponent(u);
    }
    return u;
  }

  try {
    var origFetch = window.fetch;
    window.fetch = function(input, init) {
      if (typeof input === "string") {
        if (isBadUrl(input)) return Promise.resolve(new Response("", { status: 204 }));
        input = rewriteGhostUrl(input);
      } else if (input && input.url) {
        if (isBadUrl(input.url)) return Promise.resolve(new Response("", { status: 204 }));
        var nu = rewriteGhostUrl(input.url);
        if (nu !== input.url) input = new Request(nu, input);
      }
      return origFetch.call(this, input, init);
    };
  } catch (e) {}

  try {
    var origOpen = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function(m, u) {
      var args = Array.prototype.slice.call(arguments);
      if (typeof u === "string") args[1] = rewriteGhostUrl(u);
      return origOpen.apply(this, args);
    };
  } catch (e) {}

  try {
    if (navigator.sendBeacon) {
      var origBeacon = navigator.sendBeacon.bind(navigator);
      navigator.sendBeacon = function(u, d) {
        if (isBadUrl(u)) return true;
        return origBeacon(u, d);
      };
    }
  } catch (e) {}

  // 4. INTERCEPT DYNAMIC <script> & <iframe> CREATION (NEVER SET SANDBOX!)
  try {
    var origCreate = Document.prototype.createElement;
    Document.prototype.createElement = function(tag) {
      var el = origCreate.apply(this, arguments);
      var low = String(tag || "").toLowerCase();
      if (low === "iframe") {
        var origSetAttr = el.setAttribute;
        el.setAttribute = function(k, v) {
          var kl = String(k || "").toLowerCase();
          if (kl === "sandbox") return;
          if (kl === "src" && isBadUrl(v)) { blockedCount++; notifyParent("HTV_AI_POPUP_BLOCKED", v); return; }
          return origSetAttr.call(this, k, v);
        };
      } else if (low === "script") {
        var origScrSet = el.setAttribute;
        el.setAttribute = function(k, v) {
          if (String(k || "").toLowerCase() === "src") {
            if (isBadUrl(v)) { blockedCount++; notifyParent("HTV_AI_POPUP_BLOCKED", v); return; }
            v = rewriteGhostUrl(v);
          }
          return origScrSet.call(this, k, v);
        };
      }
      return el;
    };
  } catch (e) {}

  ["click", "auxclick"].forEach(function(evName) {
    document.addEventListener(evName, function(ev) {
      var a = ev.target && ev.target.closest ? ev.target.closest("a") : null;
      if (a && a.href) {
        if (isBadUrl(a.href) || a.target === "_blank" || /ghostflix\.(top|st|cx)\/?$/i.test(a.href)) {
          ev.preventDefault(); ev.stopImmediatePropagation();
          blockedCount++;
          notifyParent("HTV_AI_POPUP_BLOCKED", a.href);
          return false;
        }
      }
    }, true);
  });

  // 5. 50ms DEEP AI DOM SENTINEL:
  //    - Forces GhostFlix "Ads" switch permanently OFF & hides it
  //    - Dismisses backup-link modal ("Got it") instantly
  //    - Destroys invisible click-hijack overlays & casino ad frames
  //    - Pins the main video iframe / player 100% x 100% edge-to-edge with ZERO white borders!
  function cleanDom() {
    var ifrs = document.querySelectorAll("iframe");
    var mainPlayerIfr = null;
    var bestArea = 0;
    for (var i = 0; i < ifrs.length; i++) {
      var f = ifrs[i];
      if (f.hasAttribute("sandbox")) f.removeAttribute("sandbox");
      if (isBadUrl(f.src)) { f.remove(); blockedCount++; notifyParent("HTV_AI_POPUP_BLOCKED", f.src); continue; }
      var fr = f.getBoundingClientRect();
      var area = fr.width * fr.height;
      if (f.src && f.src !== "about:blank" && area >= bestArea && fr.width > 120 && fr.height > 80) {
        bestArea = area;
        mainPlayerIfr = f;
      }
    }
    if (mainPlayerIfr && !mainPlayerIfr.dataset.htvMainPlayer) {
      mainPlayerIfr.dataset.htvMainPlayer = "1";
      mainPlayerIfr.setAttribute("scrolling", "no");
      if (document.body) document.body.classList.add("htv-stage-locked");
    }

    var scs = document.querySelectorAll("script[src]");
    for (var j = 0; j < scs.length; j++) {
      if (isBadUrl(scs[j].src)) { scs[j].remove(); blockedCount++; }
    }

    var nodes = document.querySelectorAll("div, a, aside, section");
    for (var o = 0; o < nodes.length; o++) {
      var node = nodes[o];
      if (node.querySelector("video, iframe")) continue;
      var cs = window.getComputedStyle(node);
      var z = parseInt(cs.zIndex, 10) || 0;
      if ((cs.position === "fixed" || cs.position === "absolute") && z >= 40) {
        var r = node.getBoundingClientRect();
        var isFullTrap = r.width >= window.innerWidth * 0.6 && r.height >= window.innerHeight * 0.6 &&
          (cs.opacity === "0" || cs.backgroundColor === "rgba(0, 0, 0, 0)") &&
          !node.querySelector("button, input, select");
        if (isFullTrap) {
          node.remove();
          blockedCount++;
          notifyParent("HTV_AI_POPUP_BLOCKED", "click-trap");
        }
      }
    }

    var btns = document.querySelectorAll("button, [role='switch'], label");
    for (var b = 0; b < btns.length; b++) {
      var el = btns[b];
      var txt = (el.textContent || "").trim();
      if (/^got it$/i.test(txt)) {
        try { el.click(); } catch (e) {}
      } else if (/^ads$/i.test(txt) || (txt.length < 12 && /\bads\b/i.test(txt))) {
        var parentBox = el.closest("div, button, label") || el;
        var sw = el.matches("[role='switch'], input[type='checkbox']") ? el : parentBox.querySelector("[role='switch'], input[type='checkbox'], button");
        if (sw) {
          var cls = String(sw.className || "") + " " + String(parentBox.className || "");
          var isOn = sw.getAttribute("aria-checked") === "true" || sw.getAttribute("data-state") === "checked" || sw.checked === true || /bg-(red|green|emerald|rose|pink|blue|violet|indigo|amber)/i.test(cls);
          if (isOn && !sw.dataset.htvOffDone) {
            sw.dataset.htvOffDone = "1";
            try { sw.click(); } catch (e) {}
          }
        }
        if (parentBox && (parentBox.textContent || "").trim().length < 16) parentBox.style.display = "none";
      }
    }
  }

  document.addEventListener("DOMContentLoaded", function() {
    cleanDom();
    notifyParent("HTV_GHOSTFLIX_LIVE", "ghostflix");
    try {
      var mo = new MutationObserver(cleanDom);
      mo.observe(document.documentElement, { childList: true, subtree: true });
    } catch (e) {}
  });
  setInterval(cleanDom, 50);
})();
</script>`;
}

export default async function handler(req) {
  if (req.method === "OPTIONS") {
    return new Response(null, {
      status: 204,
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
        "Access-Control-Allow-Headers": "Content-Type, Range, Accept"
      }
    });
  }

  const url = new URL(req.url);

  if (url.searchParams.get("ping") === "1") {
    return new Response(JSON.stringify({ ok: true, engine: "ghostflix-edge", version: "3.2.0" }), {
      status: 200,
      headers: {
        "Content-Type": "application/json; charset=utf-8",
        "Access-Control-Allow-Origin": "*",
        "Cache-Control": "no-store"
      }
    });
  }

  // 100% BACKWARD COMPATIBILITY with Flutter/Android app (/play?stream=...)
  const legacyStream = url.searchParams.get("stream");
  if (legacyStream && /^https?:\/\//i.test(legacyStream)) {
    try {
      const upstream = await fetch(legacyStream, {
        headers: {
          "User-Agent": req.headers.get("user-agent") || "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
          "Referer": new URL(legacyStream).origin + "/"
        },
        redirect: "follow"
      });
      const hdrs = new Headers(upstream.headers);
      hdrs.delete("X-Frame-Options");
      hdrs.delete("x-frame-options");
      hdrs.delete("Content-Security-Policy");
      hdrs.delete("content-security-policy");
      hdrs.set("Access-Control-Allow-Origin", "*");
      hdrs.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
      return new Response(upstream.body, { status: upstream.status, statusText: upstream.statusText, headers: hdrs });
    } catch (err) {
      return new Response("Proxy Error: " + String(err && err.message || err), { status: 500 });
    }
  }

  const id = (url.searchParams.get("id") || "").trim();
  const type = (url.searchParams.get("type") || "movie").trim().toLowerCase() === "tv" ? "tv" : "movie";
  const season = Math.max(1, parseInt(url.searchParams.get("season") || "1", 10) || 1);
  const episode = Math.max(1, parseInt(url.searchParams.get("episode") || "1", 10) || 1);
  const server = (url.searchParams.get("server") || "").trim().toLowerCase();

  if (!id || !/^\d+$/.test(id)) {
    return new Response("HANNUTV GhostFlix Edge Engine v3.2 (ghostflix.cx) is Live!", {
      status: 200,
      headers: { "Content-Type": "text/plain; charset=utf-8", "Access-Control-Allow-Origin": "*" }
    });
  }

  const proxyOrigin = url.origin;
  let target = `https://ghostflix.cx/play?id=${encodeURIComponent(id)}&type=${type}`;
  if (type === "tv") target += `&season=${season}&episode=${episode}`;
  if (server) target += `&server=${encodeURIComponent(server)}`;

  try {
    const clientIp = (req.headers.get("x-forwarded-for") || "").split(",")[0].trim();
    const reqHdrs = {
      "User-Agent": req.headers.get("user-agent") || "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1",
      "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
      "Accept-Language": "en-IN,en-US;q=0.9,en;q=0.8",
      "Referer": "https://ghostflix.cx/",
      "Cookie": "ads=false; adsEnabled=false; showAds=false; gf_ads=0; adFree=true"
    };
    if (clientIp) reqHdrs["X-Forwarded-For"] = clientIp;

    const upstream = await fetch(target, { redirect: "follow", headers: reqHdrs });
    let html = await upstream.text();

    html = html.replace(/<meta[^>]+http-equiv=["']?Content-Security-Policy["']?[^>]*>/gi, "");
    html = html.replace(/<meta[^>]+http-equiv=["']?X-Frame-Options["']?[^>]*>/gi, "");

    for (const badHost of BLOCKED_AD_DOMAINS) {
      const rx = new RegExp(`<script[^>]+${badHost.replace(/\./g, "\\.")}[^>]*>[\\s\\S]*?<\\/script>`, "gi");
      html = html.replace(rx, "");
    }

    html = html.replace(/\s+sandbox=(?:"[^"]*"|'[^']*'|[^\s>]+)/gi, "");
    html = html.replace(/(src|href)=(["'])(\/(?:_next|assets|images|static|js|css)\/[^"']+)\2/gi, (m, attr, q, p) => {
      return `${attr}=${q}${proxyOrigin}/api/gf-proxy?p=${encodeURIComponent(p)}${q}`;
    });

    const guard = buildDeepGhostflixGuard(proxyOrigin);
    if (/<head[^>]*>/i.test(html)) {
      html = html.replace(/<head[^>]*>/i, m => m + guard);
    } else {
      html = `<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">${guard}</head><body>${html}</body></html>`;
    }

    return new Response(html, {
      status: 200,
      headers: {
        "Content-Type": "text/html; charset=utf-8",
        "Access-Control-Allow-Origin": "*",
        "Cache-Control": "no-store, no-cache, must-revalidate"
      }
    });
  } catch (err) {
    return new Response(
      `<!DOCTYPE html><html><body style="margin:0;background:#000;color:#fff;font-family:sans-serif;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;text-align:center;padding:20px;"><p style="margin:0 0 12px;font-weight:700;">GhostFlix server busy — switch server or tap Reload</p></body></html>`,
      { status: 200, headers: { "Content-Type": "text/html; charset=utf-8", "Access-Control-Allow-Origin": "*" } }
    );
  }
}
