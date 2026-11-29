package me.champdev.weblock;

import android.content.Context;
import android.content.Intent;
import android.content.MutableContextWrapper;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Unified 100% AnantPlay WebActivity-Parity Server & Sub-Server Engine for HANNUTV:
 * - Pulls Server 1..30, deeplinks, domain-move matching (Sites.same), and @late hooks directly from Sites.java + Sources.java.
 * - Uses PURE AnantPlay frame.js playback triggering (postMessage({fp:'play'},'*') + safe <video>.play() + exact-rect
 *   player-only iframe tap fallback) — NEVER clicks navbar <button> elements!
 * - Full WebActivity WebChromeClient parity (grants EME/DRM permissions, allows same-site window.open, handles JS dialogs).
 * - Full WebActivity WebViewClient parity (allows about:/data:/blob:/javascript: schemes, Cloudflare "Attention Required"
 *   auto-bypass, Cloudflare "Just a moment" wait-extension, and automatic WARP-flip retry on Indian ISP errors).
 * - Keeps the live page WebView paused cleanly after stream capture so Quick Source Streams, Page Quality, & Sub/Dub
 *   all switch seamlessly inside PlayerActivity with ZERO duplicate players!
 */
final class StreamPreloader {
    private static final String TAG = "StreamPreloader";
    private static final long AUTO_SERVER_TIMEOUT_MS = 10500L;
    private static final long AUTO_SEARCH_TIMEOUT_MS = 13000L;
    private static final long MANUAL_SERVER_TIMEOUT_MS = 24000L;
    private static final long MANUAL_SEARCH_TIMEOUT_MS = 26000L;
    private static final long PAGE_CLICK_TIMEOUT_MS = 14000L;
    private static final long EXO_STALL_TIMEOUT_MS = 8500L;
    private static final int MAX_AUTO_SERVERS = 14;

    /** Only block pure pop-under/ad-network hosts in hidden extraction WebView (NEVER block embed player CDNs/workers!). */
    private static final String[] PURE_AD_HOSTS = {
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.",
        "popads.net", "popcash.net", "exoclick.com", "juicyads.com", "propellerads.com",
        "hilltopads.net", "admaven.com", "monetag.com", "adsterra.com", "highrevenueformat.com",
        "highperformanceformat.com", "effectivegatecpm.com", "profitableratecpm.com",
        "topcreativeformat.com", "bancadeltempoidea.org", "omg10.com", "histats.com",
        "mc.yandex.ru", "googletagmanager.com", "google-analytics.com", "facebook.net"
    };

    private static boolean isPureAdHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String h = host.toLowerCase(Locale.ROOT);
        for (String bad : PURE_AD_HOSTS) {
            if (h.equals(bad) || h.endsWith("." + bad) || h.contains(bad)) return true;
        }
        return false;
    }

    /**
     * Deep Document-Start Hook (injected into ALL frames including cross-origin GhostFlix embed iframes!):
     * 1. Inspects fetch() & XHR responses for #EXTM3U / <MPD and tags MULTI-AUDIO MASTER (prio 100) vs MASTER (85) vs VARIANT (30)
     *    so video-only 720p sub-playlists NEVER overwrite the multi-audio Master Playlist (fixes VidRift no-audio & missing dubs!).
     * 2. Hooks URL.createObjectURL(Blob) to capture JS-synthesized Blob HLS master playlists (unlocks Alpha/Mega/Orion/VidStuck/Cinezo!).
     * 3. Monitors <video>/<source> for direct MP4/MKV/WebM streams.
     * 4. Provides __hgKickPlay() to safely click player-overlay play buttons inside embed iframes (never navbar links!).
     */
    private static final String GHOST_HOOK_JS =
        "(function(){if(window.__hgHooked)return;window.__hgHooked=1;"
        + "var FID='f'+Math.random().toString(36).slice(2,7);"
        + "var isTop=(window===window.top);"
        + "window.__hgMap={};"
        + "var abs=function(u){try{return new URL(u,location.href).href;}catch(e){return '';}};"
        + "var norm=function(s){return (s||'').replace(/[\u2713\u2714\u2705\u25BC\u25B2\u25B6\u203A\u2039\u2192\u2190\u2022]/g,' ').replace(/\\s+/g,' ').trim();};"
        + "var LANG_RE=/\\b(hindi|hin|tamil|tam|telugu|tel|malayalam|mal|kannada|kan|bengali|ben|marathi|punjabi|gujarati|urdu|english|eng|original|orig|dual[\\s-]*audio|multi[\\s-]*(lang|audio)|dubbed|dub|subbed|sub|japanese|jpn|korean|kor|spanish|esp|french|russian|arabic|indonesian|turkish|italian|german|portuguese)\\b/i;"
        + "var WORLD_SUB_RE=/^(arabic|bengali|bulgarian|chinese|croatian|czech|danish|dutch|estonian|finnish|french|german|greek|hebrew|hungarian|indonesian|italian|japanese|korean|latvian|lithuanian|malay|norwegian|persian|polish|portuguese(\\s*\\([^)]*\\))?|romanian|russian|serbian|slovak|slovenian|spanish(\\s*\\([^)]*\\))?|swedish|thai|turkish|ukrainian|vietnamese)$/i;"
        + "var QUAL_RE=/^(auto|hd|sd|uhd|fhd|4k|8k|\\d{3,4}p(\\s*\\d*fps)?)$/i;"
        + "var DEAD_RE=/(\\b(dead|offline|broken|unavailable|failed|error|no\\s*stream|not\\s*found|stream\\s*not\\s*found|try\\s*another|select\\s*a?\\s*server|coming\\s*soon)\\b|loading\\.{2,}|\\u00B7\\s*dead$)/i;"
        + "var BAD_RE=/^(play|pause|stop|mute|unmute|volume|fullscreen|exit fullscreen|pip|picture|cast|airplay|back|close|cancel|ok|done|apply|reset|share|download|download app|next|prev|previous|forward|rewind|skip|skip intro|lock|unlock|report|help|info|about|home|search|login|sign in|sign up|register|subscribe|settings|speed|normal|skip interval|volume boost|video|fit|fill|stretch|off|on|cc|captions|subtitles|subtitle|enable|disable|telegram|discord|whatsapp|facebook|twitter|install|open app|activate windows|having server issues.*|go to settings.*|external subtitles?|upload subtitles?|add subtitles?|default|none|\\u2014|--|-|provider|cinematic.*|theatrical.*|up to \\d+p|\\d+:\\d+.*|\\d+s|\\d+(\\.\\d+)?x)$/i;"
        + "var TOOLBAR_RE=/^(quality|server|servers|subtitles?|captions?|audio|provider|source|sources|settings|speed|video|skip|auto)\\s*([\\u00B7:\\-]\\s*.*)?$/i;"
        + "var OUTER_GHOST=/^(embed|direct|nflix|premium|mega|alpha|vidrift|vidstuck|vidqueen|vidly|cinezo|hindi 2|flix)$/i;"
        + "var SKIP_ASSET=/\\.(ts|m4s|mp4|m4v|mkv|webm|aac|mp3|ogg|key|png|jpg|jpeg|webp|gif|svg|ico|woff2?|ttf|otf|css|js|mjs|map|wasm|vtt|srt|ass)(\\?|$)/i;"
        + "var classify=function(t){"
        + "  if(!t||t.length<7)return null;"
        + "  var s=t.trimStart();"
        + "  if(s.indexOf('#EXTM3U')===0){"
        + "    var hasVar=s.indexOf('#EXT-X-STREAM-INF')>=0;"
        + "    var hasAud=s.indexOf('#EXT-X-MEDIA')>=0 && s.indexOf('TYPE=AUDIO')>=0;"
        + "    var p=hasVar?(hasAud?100:85):(hasAud?90:30);"
        + "    return {m:'hls',p:p};"
        + "  }"
        + "  if(s.indexOf('<MPD')>=0){return {m:'dash',p:92};}"
        + "  return null;"
        + "};"
        + "var report=function(u,m,p){"
        + "  try{if(window.AnantPlay&&AnantPlay.ghostStream&&u&&/^https?:\\/\\//i.test(u)){"
        + "    AnantPlay.ghostStream(u,m,p,location.href,location.origin);"
        + "  }}catch(e){}"
        + "};"
        + "var reportBlob=function(txt,p){"
        + "  try{if(window.AnantPlay&&AnantPlay.ghostBlobM3u8&&txt){"
        + "    AnantPlay.ghostBlobM3u8(txt,p,location.href,location.origin);"
        + "  }}catch(e){}"
        + "};"
        + "var extractApiJson=function(txt){"
        + "  try{"
        + "    if(!txt||txt.length<20||txt.length>650000)return;"
        + "    var s=txt.trimStart();"
        + "    if(s[0]!=='{'&&s[0]!=='[')return;"
        + "    var data=JSON.parse(s);"
        + "    var found=[],seen={};"
        + "    var walk=function(node,depth,parentName){"
        + "      if(!node||depth>6||found.length>=32)return;"
        + "      if(Array.isArray(node)){"
        + "        for(var i=0;i<node.length&&found.length<32;i++)walk(node[i],depth+1,parentName);"
        + "        return;"
        + "      }"
        + "      if(typeof node!=='object')return;"
        + "      var rawU=node.file||node.url||node.src||node.link||node.stream||node.hls||node.m3u8||node.mpd||node.playlist||node.source;"
        + "      if(typeof rawU==='string'&&rawU.length>6){"
        + "        var u=/^https?:\\/\\//i.test(rawU)?rawU:(rawU[0]==='/'?abs(rawU):'');"
        + "        var isStream=/(\\.m3u8|\\.mpd|\\.mp4|m3u8|master|playlist|manifest|stream|hls|proxy|cdn)/i.test(u)||/^(hls|m3u8|dash|mp4)$/i.test(String(node.type||node.format||''));"
        + "        if(u&&isStream&&!/\\.(vtt|srt|ass|png|jpg|jpeg|webp|svg|js|css|html?)(\\?|$)/i.test(u)){"
        + "          var lbl=node.label||node.title||node.name||node.language||node.lang||node.audio||node.dub||node.server||node.provider||node.quality||node.resolution||parentName||'';"
        + "          var q=node.quality||node.resolution||'';"
        + "          var lg=node.language||node.lang||node.audio||node.dub||'';"
        + "          if(lg&&lbl&&lbl.toLowerCase().indexOf(String(lg).toLowerCase())<0)lbl=lg+' \u00B7 '+lbl;"
        + "          if(q&&lbl&&lbl.toLowerCase().indexOf(String(q).toLowerCase())<0)lbl=lbl+' '+q;"
        + "          lbl=norm(String(lbl));"
        + "          if(lbl&&lbl.length>=2&&lbl.length<=48&&!BAD_RE.test(lbl)&&!DEAD_RE.test(lbl)&&!TOOLBAR_RE.test(lbl)&&!OUTER_GHOST.test(lbl)&&!seen[u]){"
        + "            seen[u]=1;"
        + "            var m=/\\.mpd(\\?|$)/i.test(u)?'dash':(/\\.mp4(\\?|$)/i.test(u)?'mp4':'hls');"
        + "            var k=QUAL_RE.test(lbl)?'q':(LANG_RE.test(lbl)?'a':'s');"
        + "            found.push({u:u,m:m,label:lbl,kind:k});"
        + "          }"
        + "        }"
        + "      }"
        + "      var keys=Object.keys(node);"
        + "      for(var j=0;j<keys.length&&found.length<32;j++){"
        + "        var ky=keys[j],val=node[ky];"
        + "        if(val&&typeof val==='object'&&!/subtitles?|captions?|tracks/i.test(ky))walk(val,depth+1,typeof node.name==='string'?node.name:(typeof node.title==='string'?node.title:ky));"
        + "      }"
        + "    };"
        + "    walk(data,0,'');"
        + "    if(found.length>=2&&window.AnantPlay&&AnantPlay.hgApiSources){"
        + "      AnantPlay.hgApiSources(JSON.stringify(found),location.href,location.origin);"
        + "    }"
        + "  }catch(e){}"
        + "};"
        + "try{"
        + "  var oFetch=window.fetch;"
        + "  if(oFetch){"
        + "    window.fetch=function(input,init){"
        + "      var reqUrl=(typeof input==='string')?input:(input&&input.url?input.url:'');"
        + "      var pr=oFetch.apply(this,arguments);"
        + "      pr.then(function(res){"
        + "        try{"
        + "          if(!res||!res.ok||res.type==='opaque')return;"
        + "          var fu=(res.url)?res.url:abs(reqUrl);"
        + "          if(!fu||SKIP_ASSET.test(fu))return;"
        + "          var cl=parseInt((res.headers&&res.headers.get('content-length'))||'0',10)||0;"
        + "          var ct=((res.headers&&res.headers.get('content-type'))||'').toLowerCase();"
        + "          if(ct.indexOf('video/')===0 && ct.indexOf('mp2t')<0){"
        + "            if(!/\\.(ts|m4s)(\\?|$)/i.test(fu))report(fu,ct.indexOf('mp4')>=0?'mp4':'',45);"
        + "            return;"
        + "          }"
        + "          if(cl>1500000)return;"
        + "          var maybe=(ct.indexOf('mpegurl')>=0||ct.indexOf('dash')>=0||ct.indexOf('xml')>=0||ct.indexOf('json')>=0||ct.indexOf('text/plain')>=0||/m3u8|mpd|master|playlist|manifest|stream|source|server|embed|api|proxy/i.test(fu));"
        + "          if(!maybe||!res.clone)return;"
        + "          res.clone().text().then(function(txt){"
        + "            if(!txt||txt.length>1500000)return;"
        + "            var c=classify(txt);"
        + "            if(c){report(fu,c.m,c.p);return;}"
        + "            if(!isTop)extractApiJson(txt);"
        + "          }).catch(function(){});"
        + "        }catch(e){}"
        + "      }).catch(function(){});"
        + "      return pr;"
        + "    };"
        + "  }"
        + "}catch(e){}"
        + "try{"
        + "  var oOpen=XMLHttpRequest.prototype.open,oSend=XMLHttpRequest.prototype.send;"
        + "  XMLHttpRequest.prototype.open=function(m,u){this.__hgU=abs(u);return oOpen.apply(this,arguments);};"
        + "  XMLHttpRequest.prototype.send=function(){"
        + "    this.addEventListener('load',function(){"
        + "      try{"
        + "        var fu=this.responseURL||this.__hgU||'';"
        + "        if(!fu||SKIP_ASSET.test(fu))return;"
        + "        var txt='';"
        + "        if(!this.responseType||this.responseType==='text'){"
        + "          txt=this.responseText||'';"
        + "        }else if(this.responseType==='arraybuffer'&&this.response&&this.response.byteLength>16&&this.response.byteLength<1500000){"
        + "          var u8=new Uint8Array(this.response);"
        + "          var k=0;while(k<16&&k<u8.length&&(u8[k]===32||u8[k]===10||u8[k]===13||u8[k]===9))k++;"
        + "          var b0=u8[k];"
        + "          if(b0===35||b0===60||b0===123||b0===91){"
        + "            txt=new TextDecoder('utf-8').decode(u8);"
        + "          }"
        + "        }"
        + "        if(!txt||txt.length>1500000)return;"
        + "        var c=classify(txt);"
        + "        if(c){report(fu,c.m,c.p);return;}"
        + "        if(!isTop)extractApiJson(txt);"
        + "      }catch(e){}"
        + "    });"
        + "    return oSend.apply(this,arguments);"
        + "  };"
        + "}catch(e){}"
        + "try{"
        + "  var oObj=URL.createObjectURL;"
        + "  if(oObj){"
        + "    URL.createObjectURL=function(obj){"
        + "      try{"
        + "        if(obj&&typeof obj.size==='number'&&obj.size>20&&obj.size<1500000&&typeof obj.text==='function'){"
        + "          obj.text().then(function(txt){"
        + "            var c=classify(txt);"
        + "            if(c&&c.m==='hls')reportBlob(txt,c.p>=100?95:(c.p>=85?82:28));"
        + "          }).catch(function(){});"
        + "        }"
        + "      }catch(e){}"
        + "      return oObj.apply(this,arguments);"
        + "    };"
        + "  }"
        + "}catch(e){}"
        + "try{"
        + "  var checkMedia=function(el){"
        + "    try{"
        + "      var s=el.currentSrc||el.src||'';"
        + "      if(!s){var so=el.querySelector('source[src]');if(so)s=so.src||'';}"
        + "      if(s&&/^https?:\\/\\//i.test(s)){"
        + "        if(/\\.m3u8(\\?|$)|m3u8/i.test(s))report(s,'hls',60);"
        + "        else if(/\\.mpd(\\?|$)/i.test(s))report(s,'dash',88);"
        + "        else if(/\\.(mp4|m4v|mkv|webm)(\\?|$)/i.test(s))report(s,'mp4',48);"
        + "      }"
        + "    }catch(e){}"
        + "  };"
        + "  var oPlay=HTMLMediaElement.prototype.play;"
        + "  if(oPlay){"
        + "    HTMLMediaElement.prototype.play=function(){checkMedia(this);return oPlay.apply(this,arguments);};"
        + "  }"
        + "  setInterval(function(){"
        + "    try{var vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++)checkMedia(vs[i]);}catch(e){}"
        + "  },1200);"
        + "}catch(e){}"
        + "var isVis=function(el){"
        + "  if(!el||!el.getBoundingClientRect)return false;"
        + "  var cs=getComputedStyle(el);"
        + "  if(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity||'1')<0.05)return false;"
        + "  var r=el.getBoundingClientRect();"
        + "  return r.width>=16&&r.height>=14&&r.bottom>0&&r.right>0;"
        + "};"
        + "var wakeControls=function(){"
        + "  try{"
        + "    var cx=Math.floor(window.innerWidth*0.5),cy=Math.floor(window.innerHeight*0.5);"
        + "    var targets=[document.body,document.documentElement];"
        + "    var vs=document.querySelectorAll('video,[class*=\"player\" i],[class*=\"video\" i],[class*=\"controls\" i],[class*=\"plyr\" i],[class*=\"jw\" i],[class*=\"vjs\" i]');"
        + "    for(var i=0;i<vs.length&&i<6;i++)targets.push(vs[i]);"
        + "    for(var j=0;j<targets.length;j++){"
        + "      var t=targets[j];if(!t)continue;"
        + "      try{t.dispatchEvent(new MouseEvent('mousemove',{bubbles:true,clientX:cx,clientY:cy}));}catch(e){}"
        + "      try{t.dispatchEvent(new MouseEvent('mouseenter',{bubbles:true,clientX:cx,clientY:cy}));}catch(e){}"
        + "      try{if(window.PointerEvent)t.dispatchEvent(new PointerEvent('pointermove',{bubbles:true,clientX:cx,clientY:cy}));}catch(e){}"
        + "    }"
        + "  }catch(e){}"
        + "};"
        + "var isActiveEl=function(el){"
        + "  try{"
        + "    if(!el)return false;"
        + "    if(el.getAttribute('aria-checked')==='true'||el.getAttribute('aria-selected')==='true'||el.getAttribute('aria-pressed')==='true'||el.getAttribute('data-active')==='true')return true;"
        + "    var ds=(el.getAttribute('data-state')||'').toLowerCase();"
        + "    if(ds==='checked'||ds==='active'||ds==='on'||ds==='selected')return true;"
        + "    var cl=String(el.className||'').toLowerCase();"
        + "    if(/\\b(active|selected|current|is-active|is-selected)\\b/.test(cl))return true;"
        + "    var txt=el.textContent||'';"
        + "    if(txt.indexOf('\u2713')>=0||txt.indexOf('\u2714')>=0||/\\bplaying\\b/i.test(txt))return true;"
        + "  }catch(e){}"
        + "  return false;"
        + "};"
        + "var cleanItemText=function(el){"
        + "  var raw=(el.innerText||el.textContent||'').replace(/\\r?\\n+/g,' \u00B7 ');"
        + "  var s=norm(raw);"
        + "  s=s.replace(/\\s*\u00B7\\s*\\d+$/,'').replace(/\\s+\\d+$/,'').replace(/\\s*\u00B7\\s*(tap|top|playing)$/i,'').replace(/\\s+(tap|top)$/i,'').trim();"
        + "  s=s.replace(/\\s*\u00B7\\s*\u00B7\\s*/g,' \u00B7 ').replace(/^\u00B7\\s*|\\s*\u00B7$/g,'').trim();"
        + "  return s;"
        + "};"
        + "var secKind=function(t){"
        + "  var s=norm(t).toLowerCase();"
        + "  if(!s||s.length>36)return '';"
        + "  if(/^(server|servers|mirror|mirrors|provider|providers|host|hosts|stream|streams|backup|backups)(\\s*\\(?\\d+\\)?)?$/.test(s))return 's';"
        + "  if(/^(source|sources|audio|audios|audio\\s*tracks?|dub|dubs|dubbed|sound|languages?|audio\\s*languages?)(\\s*\\(?\\d+\\)?)?$/.test(s))return 'a';"
        + "  if(/^(quality|qualities|resolution|resolutions|video\\s*quality)$/.test(s))return 'q';"
        + "  if(/^(subtitle|subtitles|caption|captions|cc|text|speed|playback|skip|skip\\s*interval|volume|volume\\s*boost|video|appearance|font|settings|external\\s*subtitles?)$/.test(s))return 'x';"
        + "  return '';"
        + "};"
        + "var isSubContainer=function(el){"
        + "  try{"
        + "    var cur=el;"
        + "    for(var d=0;d<4&&cur&&cur!==document.body;d++){"
        + "      if(cur.__hgSubZone)return true;"
        + "      var txt=cur.innerText||'';"
        + "      if(/external\\s*subtitles|upload\\s*subtitle|subtitle\\s*settings|caption\\s*settings/i.test(txt))return true;"
        + "      var kids=cur.querySelectorAll('button,[role=menuitem],[role=option],li');"
        + "      if(kids.length>=6&&kids.length<=60){"
        + "        var wHits=0;"
        + "        for(var i=0;i<kids.length;i++){if(WORLD_SUB_RE.test(cleanItemText(kids[i])))wHits++;}"
        + "        if(wHits>=5)return true;"
        + "      }"
        + "      cur=cur.parentElement;"
        + "    }"
        + "  }catch(e){}"
        + "  return false;"
        + "};"
        + "var skipOuter=function(el){"
        + "  if(!isTop)return false;"
        + "  var fs=document.querySelectorAll('iframe');"
        + "  for(var i=0;i<fs.length;i++){var r=fs[i].getBoundingClientRect();if(r.width>=200&&r.height>=120)return true;}"
        + "  var rc=el.getBoundingClientRect();"
        + "  if(rc.top<78)return true;"
        + "  if(OUTER_GHOST.test(cleanItemText(el)))return true;"
        + "  return false;"
        + "};"
        + "var hgCollect=function(gen,openerEl){"
        + "  try{"
        + "    if(isTop){"
        + "      var fs=document.querySelectorAll('iframe');"
        + "      for(var fi=0;fi<fs.length;fi++){var fr=fs[fi].getBoundingClientRect();if(fr.width>=200&&fr.height>=120)return {n:0,a:0};}"
        + "    }"
        + "    var out=[],dedup={},audCnt=0;"
        + "    var addItem=function(el,kind,label,on,sel,optVal){"
        + "      label=norm(label);"
        + "      if(!label||label.length<2||label.length>52)return;"
        + "      if(BAD_RE.test(label)||DEAD_RE.test(label)||TOOLBAR_RE.test(label)||OUTER_GHOST.test(label))return;"
        + "      if(skipOuter(el)||isSubContainer(el))return;"
        + "      if(kind==='a'&&WORLD_SUB_RE.test(label))return;"
        + "      if(kind==='s'&&QUAL_RE.test(label))kind='q';"
        + "      if(kind==='q'&&!QUAL_RE.test(label))return;"
        + "      var dk=kind+'|'+label.toLowerCase();"
        + "      if(dedup[dk])return;"
        + "      dedup[dk]=1;"
        + "      var k='hg:'+FID+':'+kind+':'+label.toLowerCase().replace(/[^a-z0-9]+/g,'_').slice(0,28);"
        + "      window.__hgMap[k]={el:el,label:label,kind:kind,opener:openerEl||null,sel:sel||null,optVal:optVal||''};"
        + "      out.push({k:k,label:label,kind:kind,on:!!on});"
        + "      if(kind==='a')audCnt++;"
        + "      if(kind==='s'&&LANG_RE.test(label)&&!WORLD_SUB_RE.test(label)){"
        + "        var ak='a|'+label.toLowerCase();"
        + "        if(!dedup[ak]){"
        + "          dedup[ak]=1;audCnt++;"
        + "          var ka='hg:'+FID+':a:'+label.toLowerCase().replace(/[^a-z0-9]+/g,'_').slice(0,28);"
        + "          window.__hgMap[ka]={el:el,label:label,kind:'a',opener:openerEl||null,sel:sel||null,optVal:optVal||''};"
        + "          out.push({k:ka,label:label,kind:'a',on:!!on});"
        + "        }"
        + "      }"
        + "    };"
        + "    var heads=document.querySelectorAll('h1,h2,h3,h4,h5,h6,div,span,p,label,header');"
        + "    for(var h=0;h<heads.length;h++){"
        + "      var hd=heads[h];"
        + "      if(!isVis(hd)||hd.children.length>2)continue;"
        + "      var sk=secKind(hd.textContent||'');"
        + "      if(!sk)continue;"
        + "      var container=hd.parentElement;"
        + "      if(!container)continue;"
        + "      var sibs=container.children;"
        + "      var startIdx=-1;"
        + "      for(var si=0;si<sibs.length;si++){if(sibs[si]===hd){startIdx=si;break;}}"
        + "      if(startIdx<0)continue;"
        + "      if(sk==='x'){"
        + "        for(var xi=startIdx+1;xi<sibs.length;xi++){"
        + "          var xsib=sibs[xi];"
        + "          if(xsib.children.length<=2&&secKind(xsib.textContent||'')&&secKind(xsib.textContent||'')!=='x')break;"
        + "          xsib.__hgSubZone=1;"
        + "        }"
        + "        continue;"
        + "      }"
        + "      var collectedInSec=0;"
        + "      for(var ni=startIdx+1;ni<sibs.length;ni++){"
        + "        var sib=sibs[ni];"
        + "        if(!isVis(sib))continue;"
        + "        if(sib.children.length<=2&&secKind(sib.textContent||''))break;"
        + "        var cands=sib.matches('button,[role=menuitem],[role=menuitemradio],[role=option],[role=radio],li,a')?[sib]:Array.prototype.slice.call(sib.querySelectorAll('button,[role=menuitem],[role=menuitemradio],[role=option],[role=radio],li'));"
        + "        if(!cands.length){"
        + "          var cs2=getComputedStyle(sib);"
        + "          if(cs2.cursor==='pointer'||sib.onclick)cands=[sib];"
        + "        }"
        + "        for(var ci=0;ci<cands.length;ci++){"
        + "          var ce=cands[ci];"
        + "          if(!isVis(ce))continue;"
        + "          if(ce.children.length<=2&&secKind(ce.textContent||''))continue;"
        + "          var lb=cleanItemText(ce);"
        + "          if(!lb||lb.length>52)continue;"
        + "          addItem(ce,sk,lb,isActiveEl(ce),null,null);"
        + "          collectedInSec++;"
        + "        }"
        + "      }"
        + "      if(collectedInSec===0&&container.parentElement){"
        + "        var gp=container.parentElement;"
        + "        var gbtns=gp.querySelectorAll('button,[role=menuitem],[role=menuitemradio],[role=option],li,[class*=server i],[class*=source i],[class*=item i]');"
        + "        for(var gi=0;gi<gbtns.length;gi++){"
        + "          var ge=gbtns[gi];"
        + "          if(!isVis(ge)||ge===hd||ge.contains(hd))continue;"
        + "          if(ge.children.length<=2&&secKind(ge.textContent||''))continue;"
        + "          var glb=cleanItemText(ge);"
        + "          if(glb&&glb.length>=2&&glb.length<=52)addItem(ge,sk,glb,isActiveEl(ge),null,null);"
        + "        }"
        + "      }"
        + "    }"
        + "    var sels=document.querySelectorAll('select');"
        + "    for(var sl=0;sl<sels.length;sl++){"
        + "      var sel=sels[sl];if(!isVis(sel)||sel.options.length<2||isSubContainer(sel))continue;"
        + "      var skSel='s',lHits=0,qHits=0,wHits=0;"
        + "      for(var oi=0;oi<sel.options.length;oi++){"
        + "        var ot=norm(sel.options[oi].textContent||'');"
        + "        if(LANG_RE.test(ot))lHits++;if(QUAL_RE.test(ot))qHits++;if(WORLD_SUB_RE.test(ot))wHits++;"
        + "      }"
        + "      if(wHits>=5)continue;"
        + "      if(qHits>=sel.options.length-1)skSel='q';else if(lHits>=1)skSel='a';"
        + "      for(var oi2=0;oi2<sel.options.length;oi2++){"
        + "        var opt=sel.options[oi2];"
        + "        addItem(sel,skSel,opt.textContent||opt.value,opt.selected,sel,opt.value);"
        + "      }"
        + "    }"
        + "    var btns=document.querySelectorAll('button,[role=menuitem],[role=menuitemradio],[role=option],[role=tab],li');"
        + "    for(var bi=0;bi<btns.length;bi++){"
        + "      var b=btns[bi];if(!isVis(b)||isSubContainer(b))continue;"
        + "      var bl=cleanItemText(b);"
        + "      if(!bl||bl.length<2||bl.length>46||BAD_RE.test(bl)||DEAD_RE.test(bl)||TOOLBAR_RE.test(bl)||OUTER_GHOST.test(bl))continue;"
        + "      if(/^(server|mirror|source|stream|orion|vela|titan|atlas|lyra|sealx|alice|mongo|elite|fogs|als|prism|comet|flux|nimbus|citadel|edge|andromeda|obsidian|jet|nightshade|bloodstone|darkmatter|nova|beta|gamma|delta|omega|hydra|viper|apex|turbo|fast|backup|main)\\b/i.test(bl)){"
        + "        addItem(b,'s',bl,isActiveEl(b),null,null);"
        + "      }else if(/\\b(hindi|tamil|telugu|malayalam|kannada|punjabi|marathi|dual[\\s-]*audio|multi[\\s-]*lang|dubbed|dub|original)\\b/i.test(bl)&&!/subtitle|caption/i.test(bl)){"
        + "        addItem(b,/falcon|raven|owl|sealx|alice|mongo|elite|fogs|als|1080p|720p/i.test(bl)?'s':'a',bl,isActiveEl(b),null,null);"
        + "      }"
        + "    }"
        + "    if(out.length&&window.AnantPlay&&AnantPlay.hgMenus){"
        + "      AnantPlay.hgMenus(JSON.stringify(out),gen||0,FID);"
        + "    }"
        + "    return {n:out.length,a:audCnt};"
        + "  }catch(e){return {n:0,a:0};}"
        + "};"
        + "var findTriggers=function(){"
        + "  var trigs=[],seen=[];"
        + "  var els=document.querySelectorAll('button,[role=button],[aria-haspopup]');"
        + "  var wh=window.innerHeight||400;"
        + "  for(var i=0;i<els.length;i++){"
        + "    var e=els[i];if(!isVis(e)||skipOuter(e))continue;"
        + "    var r=e.getBoundingClientRect();"
        + "    if(r.width>260||r.height>90)continue;"
        + "    var meta=norm((e.textContent||'')+' '+(e.getAttribute('aria-label')||'')+' '+(e.getAttribute('title')||'')+' '+(e.getAttribute('data-tooltip')||'')+' '+(e.className||'')).toLowerCase();"
        + "    if(/(subtitle|caption|\\bcc\\b)/.test(meta)&&!/(audio|lang|dub|track|voice|sound)/.test(meta))continue;"
        + "    if(/play|pause|mute|volume|fullscreen|pip|cast|back|close|share|download|next|prev|forward|rewind|skip|lock|report|home|search/.test(meta)&&!/quality|server|source|settings|audio|dub|lang|cloud|mirror/.test(meta))continue;"
        + "    var score=0;"
        + "    if(/\\b(server|servers|cloud|mirror|provider)\\b/.test(meta))score+=14;"
        + "    if(/\\b(audio|language|languages|dub|voice|tracks?)\\b/.test(meta))score+=13;"
        + "    if(/\\b(source|sources)\\b/.test(meta))score+=11;"
        + "    if(/\\b(quality)\\b/.test(meta))score+=9;"
        + "    if(/\\b(settings|gear|cog|layers|list|menu)\\b/.test(meta))score+=7;"
        + "    if(score===0&&!isTop&&e.querySelector('svg')&&norm(e.textContent||'').length<=14&&r.width>=20&&r.width<=80&&r.height>=20&&r.height<=64){"
        + "      if(r.top<110||r.bottom>wh-110){"
        + "        if(e.getAttribute('aria-haspopup')||/icon|btn|control/i.test(meta))score=4;"
        + "      }"
        + "    }"
        + "    if(score>0&&seen.indexOf(e)<0){seen.push(e);trigs.push({el:e,sc:score});}"
        + "  }"
        + "  trigs.sort(function(a,b){return b.sc-a.sc;});"
        + "  return trigs.slice(0,4).map(function(x){return x.el;});"
        + "};"
        + "var forwardToKids=function(msg){"
        + "  try{"
        + "    var fs=document.querySelectorAll('iframe');"
        + "    for(var fi=0;fi<fs.length;fi++){try{fs[fi].contentWindow.postMessage(msg,'*');}catch(e){}}"
        + "    return fs.length;"
        + "  }catch(e){return 0;}"
        + "};"
        + "var hgProbe=function(gen,depth){"
        + "  try{"
        + "    var d=depth||0;"
        + "    if(d>4)return;"
        + "    var kids=forwardToKids({fp:'hgscan',gen:gen,d:d+1});"
        + "    if(isTop&&kids>0)return;"
        + "    wakeControls();"
        + "    setTimeout(function(){"
        + "      var res0=hgCollect(gen,null);"
        + "      var trigs=findTriggers();"
        + "      if(!trigs.length){"
        + "        if(window.AnantPlay&&AnantPlay.hgScanDone)AnantPlay.hgScanDone(gen||0);"
        + "        return;"
        + "      }"
        + "      var idx=0,totalA=res0.a||0,totalN=res0.n||0;"
        + "      var step=function(){"
        + "        if(idx>=trigs.length||(totalN>=6&&totalA>=2)){"
        + "          if(window.AnantPlay&&AnantPlay.hgScanDone)AnantPlay.hgScanDone(gen||0);"
        + "          return;"
        + "        }"
        + "        var t=trigs[idx++];"
        + "        wakeControls();"
        + "        try{if(t&&t.isConnected&&isVis(t))t.click();}catch(e){}"
        + "        setTimeout(function(){"
        + "          var g=hgCollect(gen,t);"
        + "          totalN+=g.n||0;totalA+=g.a||0;"
        + "          setTimeout(step,200);"
        + "        },420);"
        + "      };"
        + "      step();"
        + "    },220);"
        + "  }catch(e){}"
        + "};"
        + "var fireClick=function(el){"
        + "  try{el.click();}catch(e){}"
        + "  try{el.dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true,view:window}));}catch(e){}"
        + "};"
        + "var findByLabel=function(label){"
        + "  var want=norm(label).toLowerCase();"
        + "  var els=document.querySelectorAll('button,[role=menuitem],[role=menuitemradio],[role=option],[role=radio],li,div,span');"
        + "  for(var i=0;i<els.length;i++){"
        + "    var e=els[i];if(!isVis(e)||e.children.length>5||isSubContainer(e))continue;"
        + "    if(cleanItemText(e).toLowerCase()===want)return e;"
        + "  }"
        + "  for(var j=0;j<els.length;j++){"
        + "    var e2=els[j];if(!isVis(e2)||e2.children.length>4||isSubContainer(e2))continue;"
        + "    var t2=cleanItemText(e2).toLowerCase();"
        + "    if(t2&&want&&(t2.indexOf(want)>=0||want.indexOf(t2)>=0))return e2;"
        + "  }"
        + "  return null;"
        + "};"
        + "var hgClick=function(k,kind,label,depth){"
        + "  try{"
        + "    var d=depth||0;if(d>4)return;"
        + "    forwardToKids({fp:'hgclick',k:k,kind:kind,label:label,d:d+1});"
        + "    if(isTop&&document.querySelectorAll('iframe').length>0)return;"
        + "    var rec=window.__hgMap[k];"
        + "    if(!rec&&label){"
        + "      var keys=Object.keys(window.__hgMap);"
        + "      for(var ki=0;ki<keys.length;ki++){if(window.__hgMap[keys[ki]].label.toLowerCase()===norm(label).toLowerCase()){rec=window.__hgMap[keys[ki]];break;}}"
        + "    }"
        + "    if(!rec){"
        + "      wakeControls();"
        + "      var directEl=label?findByLabel(label):null;"
        + "      if(directEl){fireClick(directEl);return;}"
        + "      return;"
        + "    }"
        + "    if(rec.sel&&rec.sel.isConnected){"
        + "      rec.sel.value=rec.optVal;"
        + "      rec.sel.dispatchEvent(new Event('input',{bubbles:true}));"
        + "      rec.sel.dispatchEvent(new Event('change',{bubbles:true}));"
        + "      setTimeout(function(){hgCollect(0,null);},850);"
        + "      return;"
        + "    }"
        + "    var doTap=function(target){"
        + "      if(!target)return;"
        + "      var beforeCount=document.querySelectorAll('button,li,[role=menuitem],[role=option]').length;"
        + "      fireClick(target);"
        + "      setTimeout(function(){"
        + "        hgCollect(0,rec.opener);"
        + "        var afterCount=document.querySelectorAll('button,li,[role=menuitem],[role=option]').length;"
        + "        if(afterCount>beforeCount+1&&target.parentElement){"
        + "          var kids=target.parentElement.querySelectorAll('button,li,[role=menuitem],[role=option]');"
        + "          var pick=null;"
        + "          for(var i=0;i<kids.length;i++){"
        + "            var kd=kids[i];if(kd===target||!isVis(kd))continue;"
        + "            var kt=cleanItemText(kd);"
        + "            if(!kt||BAD_RE.test(kt)||DEAD_RE.test(kt)||TOOLBAR_RE.test(kt))continue;"
        + "            if(!pick)pick=kd;"
        + "            if(/hindi/i.test(kt)&&/1080/i.test(kt)){pick=kd;break;}"
        + "            if(/hindi/i.test(kt)&&!/hindi/i.test(cleanItemText(pick)))pick=kd;"
        + "          }"
        + "          if(pick)fireClick(pick);"
        + "        }"
        + "      },340);"
        + "      setTimeout(function(){hgCollect(0,rec.opener);},1200);"
        + "    };"
        + "    wakeControls();"
        + "    if(rec.el&&rec.el.isConnected&&isVis(rec.el)){"
        + "      doTap(rec.el);"
        + "    }else{"
        + "      var op=rec.opener;"
        + "      if(!op||!op.isConnected){var ts=findTriggers();if(ts.length)op=ts[0];}"
        + "      if(op&&op.isConnected){"
        + "        fireClick(op);"
        + "        setTimeout(function(){doTap(findByLabel(rec.label));},380);"
        + "      }else{"
        + "        doTap(findByLabel(rec.label));"
        + "      }"
        + "    }"
        + "  }catch(e){}"
        + "};"
        + "window.__hgKickPlay=function(depth){"
        + "  try{"
        + "    var d=depth||0;if(d>4)return;"
        + "    forwardToKids({fp:'hgplay',d:d+1});"
        + "    var vs=document.querySelectorAll('video');"
        + "    for(var i=0;i<vs.length;i++){try{vs[i].muted=true;vs[i].play().catch(function(){});}catch(e){}}"
        + "    if(!isTop){"
        + "      var sels='.vjs-big-play-button,.jw-icon-display,.plyr__control--overlaid,[data-plyr=\"play\"],[aria-label=\"Play\" i],[class*=\"play-btn\" i],[class*=\"playButton\" i]';"
        + "      var btns=document.querySelectorAll(sels);"
        + "      for(var j=0;j<btns.length;j++){"
        + "        var b=btns[j];if(b.tagName==='A')continue;"
        + "        var r=b.getBoundingClientRect();"
        + "        if(r.width>=24&&r.height>=24&&r.top>40&&r.bottom<window.innerHeight-20){try{b.click();}catch(e){}}"
        + "      }"
        + "    }"
        + "  }catch(e){}"
        + "};"
        + "window.addEventListener('message',function(ev){"
        + "  try{"
        + "    if(!ev.data)return;"
        + "    if(ev.data.fp==='hgplay')window.__hgKickPlay(ev.data.d||0);"
        + "    else if(ev.data.fp==='hgscan')hgProbe(ev.data.gen||0,ev.data.d||0);"
        + "    else if(ev.data.fp==='hgclick')hgClick(ev.data.k,ev.data.kind,ev.data.label,ev.data.d||0);"
        + "  }catch(e){}"
        + "});"
        + "})();";

    interface StatusListener {
        void onStatus(String message, boolean ready);
    }

    interface ReadyCallback {
        void onStreamReady(HotResult result);
        void onAllFailed(String message);
    }

    interface MasterUpgradeListener {
        void onMasterUpgrade(HotResult result);
    }

    private static final class StreamCand {
        final String url;
        final String mime;   // "hls" | "dash" | "mp4" | "flv" | ""
        final int priority;
        final String referer;
        final String origin;
        final Map<String, String> headers;
        StreamCand(String url, String mime, int priority, String referer, String origin, Map<String, String> headers) {
            this.url = url;
            this.mime = mime == null ? "" : mime;
            this.priority = priority;
            this.referer = referer;
            this.origin = origin;
            this.headers = headers == null ? Collections.emptyMap() : new HashMap<>(headers);
        }
    }

    static final class HotResult {
        final String url;
        final boolean dash;
        final String streamMime;
        final String headersJson;
        final ArrayList<String> subs;
        final String siteName;
        final String siteUrl;
        final String pageTitle;
        final String pageUrl;
        final String poster;
        final int serverNumber;
        final String ghostServerKey;
        final String ghostServerName;
        final Map<String, String[]> pageServers;
        final Map<String, String[]> pageQualities;
        final Map<String, String[]> pageAudios;
        ExoPlayer hotPlayer;
        MediaItem.Builder hotMediaItem;
        List<MediaItem.SubtitleConfiguration> hotSubList;
        SpeechMeter hotMeter;
        long hotResumeMs;
        boolean playerReady;

        HotResult(String url, boolean dash, String streamMime, String headersJson, ArrayList<String> subs,
                  String siteName, String siteUrl, String pageTitle, String pageUrl, String poster,
                  int serverNumber, String ghostServerKey, String ghostServerName,
                  Map<String, String[]> ps, Map<String, String[]> pq, Map<String, String[]> pa) {
            this.url = url;
            this.dash = dash;
            this.streamMime = streamMime == null ? "" : streamMime;
            this.headersJson = headersJson;
            this.subs = subs;
            this.siteName = siteName;
            this.siteUrl = siteUrl;
            this.pageTitle = pageTitle;
            this.pageUrl = pageUrl;
            this.poster = poster;
            this.serverNumber = serverNumber;
            this.ghostServerKey = ghostServerKey == null ? "" : ghostServerKey;
            this.ghostServerName = ghostServerName == null ? "Direct" : ghostServerName;
            this.pageServers = new LinkedHashMap<>(ps);
            this.pageQualities = new LinkedHashMap<>(pq);
            this.pageAudios = new LinkedHashMap<>(pa);
        }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int sessionGen = 0;
    private static int kickGen = 0;

    private static Intent baseIntent;
    private static final class TargetServer {
        final String name, url, ghostKey;
        final int num;
        TargetServer(String name, String url, int num, String ghostKey) {
            this.name = name;
            this.url = url;
            this.num = num;
            this.ghostKey = ghostKey == null ? "" : ghostKey;
        }
    }
    private static final List<TargetServer> queue = new ArrayList<>();
    private static int queueIdx = 0;
    private static boolean autoFailover = true;

    private static ViewGroup activeHost;
    private static MutableContextWrapper headlessCtx;
    private static WebView headless;
    private static Sniffer sniffer;
    private static String frameHook;
    private static String pendingQuery, pendingPick;
    private static int searchTries;
    private static int[] pendingEpAfterLoad;
    private static boolean holdForEpisode, episodeFound;
    private static TargetServer curSite;
    private static int curServerNum;
    private static String curPageUrl = "", curPageTitle = "", curPoster = "";
    private static String audioTriedAt = "", audioNoop = "";
    private static boolean retriedWarpFlip = false;
    private static boolean curUsingWarp = true;
    private static final Map<String, String[]> pServers = new LinkedHashMap<>(), pQualities = new LinkedHashMap<>(), pAudios = new LinkedHashMap<>();
    private static final Map<String, StreamCand> pApiUrls = new LinkedHashMap<>();
    private static final java.util.Set<String> triedSubKeys = new java.util.HashSet<>();
    private static int scanGen = 0, serversGen = 0, qualitiesGen = 0, apiSeq = 0;
    private static volatile boolean scanDone = false;
    private static volatile boolean deepScanning = false;
    private static volatile boolean handoffWaiting = false;
    private static Runnable handoffTask;
    private static Runnable delayedPauseTask;

    private static volatile boolean running;
    private static volatile boolean failedAll;
    private static volatile String lastStatus = "";
    private static HotResult readyResult;
    private static StatusListener statusListener;
    private static ReadyCallback readyCallback;
    private static Runnable pageMenusListener;
    private static MasterUpgradeListener masterUpgradeListener;
    private static volatile StreamCand bestCand;
    private static volatile int deliveredPriority = 0;
    private static volatile boolean deliveredForSession = false;
    private static int blobSeq = 0;

    private static Runnable serverTimeoutTask;
    private static Runnable warmPauseTask;
    private static Runnable exoStallTimeoutTask;

    /** Ultra-fast ExoPlayer LoadControl tuned for instant 0.35s playback start & smooth seeking. */
    static DefaultLoadControl fastLoadControl() {
        int bytes = PlayerStats.bufferBytes(Runtime.getRuntime().maxMemory());
        return new DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 60000, 350, 750)
            .setBackBuffer(15000, true)
            .setTargetBufferBytes(bytes)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build();
    }

    /** Creates an invisible full-screen background host container (place at index 0 behind opaque UI!). */
    static FrameLayout createHostContainer(Context c) {
        FrameLayout host = new FrameLayout(c) {
            @Override public boolean onInterceptTouchEvent(MotionEvent ev) { return true; }
            @Override public boolean onTouchEvent(MotionEvent ev) { return false; }
        };
        host.setFocusable(false);
        host.setFocusableInTouchMode(false);
        host.setClickable(false);
        host.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return host;
    }

    /** Mounts the live extractor WebView into the active screen's full-size host so Chromium renders at full viewport size! */
    static void attachHost(ViewGroup host) {
        if (host == null) return;
        activeHost = host;
        if (headless != null) {
            mountWebViewToActiveHost(headless);
        }
    }

    /** Keeps active extraction WebView awake if host Activity resumes during server loading. */
    static void onHostResume() {
        if (running && headless != null) {
            try {
                headless.onResume();
                headless.resumeTimers();
            } catch (Throwable ignored) { }
        }
    }

    /** Safely detaches the host when an Activity is destroyed (never leaks Activity window!). */
    static void detachHost(ViewGroup host) {
        if (host == null) return;
        if (headless != null && headless.getParent() == host) {
            try { host.removeView(headless); } catch (Throwable ignored) { }
            if (headlessCtx != null && App.app != null) {
                try { headlessCtx.setBaseContext(new ContextThemeWrapper(App.app, R.style.AppTheme)); } catch (Throwable ignored) { }
            }
        }
        if (activeHost == host) activeHost = null;
    }

    private static void mountWebViewToActiveHost(WebView wv) {
        if (wv == null || activeHost == null) return;
        try {
            if (wv.getParent() != activeHost) {
                if (wv.getParent() instanceof ViewGroup) {
                    ((ViewGroup) wv.getParent()).removeView(wv);
                }
                if (headlessCtx != null && activeHost.getContext() != null) {
                    headlessCtx.setBaseContext(activeHost.getContext());
                }
                wv.setVisibility(View.VISIBLE);
                wv.setAlpha(1f);
                wv.setFocusable(false);
                wv.setFocusableInTouchMode(false);
                activeHost.addView(wv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            if (running) {
                wv.onResume();
                wv.resumeTimers();
            }
        } catch (Throwable t) {
            Log.w(TAG, "mountWebViewToActiveHost: " + t.getMessage());
        }
    }

    static boolean isStealthWebIntent(Intent in) {
        if (in == null || in.getComponent() == null) return false;
        if (!WebActivity.class.getName().equals(in.getComponent().getClassName())) return false;
        return in.getBooleanExtra("stealth", false)
            || in.getBooleanExtra("play", false)
            || in.getStringExtra("q") != null
            || (in.getStringExtra("imdb") != null && !in.getStringExtra("imdb").isEmpty());
    }

    static boolean isActive() { return running || readyResult != null || failedAll; }
    static boolean isRunning() { return running; }
    static boolean isFailedAll() { return failedAll; }
    static boolean hasReady() { return readyResult != null; }
    static boolean hasLivePage() { return headless != null && curSite != null; }
    static String statusText() { return lastStatus; }
    static Intent activeBaseIntent() { return baseIntent; }
    static String liveSiteUrl() { return curSite != null ? curSite.url : ""; }
    static Map<String, String[]> liveServers() { return pServers; }
    static Map<String, String[]> liveQualities() { return pQualities; }
    static Map<String, String[]> liveAudios() { return pAudios; }
    static boolean isDeepScanning() { return deepScanning; }
    static boolean isUsingWarp() { return curUsingWarp; }

    /** Wakes the hidden embed WebView and silently probes its Quality/Servers/Source popovers (NEVER Subtitles or outer GhostFlix bar!). */
    static void rescanInnerMenus() {
        main.post(() -> {
            if (headless == null || curSite == null) return;
            final int gen = sessionGen;
            deepScanning = true;
            cancelDelayedPause();
            Runnable ml = pageMenusListener;
            if (ml != null) ml.run();
            try {
                mountWebViewToActiveHost(headless);
                headless.onResume();
                headless.resumeTimers();
                int g = ++scanGen;
                headless.evaluateJavascript("postMessage({fp:'hgscan',gen:" + g + ",d:0},'*');", null);
            } catch (Throwable ignored) { }
            delayedPauseTask = () -> {
                if (gen == sessionGen && !running) {
                    deepScanning = false;
                    pauseHeadlessQuietly();
                    Runnable ml2 = pageMenusListener;
                    if (ml2 != null) ml2.run();
                }
            };
            main.postDelayed(delayedPauseTask, 5500L);
        });
    }

    /** Returns {key, label} of the next GhostFlix sub-server after the active one (wraps around); null if <= 1 sub-server. */
    static String[] nextSubServer() {
        if (pServers.size() < 2) return null;
        List<String> keys = new ArrayList<>(pServers.keySet());
        int activeIdx = -1;
        for (int i = 0; i < keys.size(); i++) {
            String[] v = pServers.get(keys.get(i));
            if (v != null && !v[1].isEmpty()) { activeIdx = i; break; }
        }
        int nextIdx = (activeIdx + 1) % keys.size();
        String k = keys.get(nextIdx);
        String[] v = pServers.get(k);
        return new String[]{k, v != null ? v[0] : "Server"};
    }

    /** Picks the next untried GhostFlix sub-server for automatic failover during Ad prewarm or stall. */
    private static String[] nextUntriedSubServer() {
        for (Map.Entry<String, String[]> e : pServers.entrySet()) {
            String k = e.getKey();
            String[] v = e.getValue();
            if (v != null && v[1].isEmpty() && !triedSubKeys.contains(k)) {
                return new String[]{k, v[0]};
            }
        }
        return null;
    }

    static void setPageMenusListener(Runnable r) {
        pageMenusListener = r;
    }

    static void setMasterUpgradeListener(MasterUpgradeListener l) {
        masterUpgradeListener = l;
    }

    static void setStatusListener(StatusListener l) {
        statusListener = l;
        if (l != null && !lastStatus.isEmpty()) {
            main.post(() -> l.onStatus(lastStatus, readyResult != null));
        }
    }

    static void attachReadyCallback(ReadyCallback cb) {
        readyCallback = cb;
        if (cb == null) return;
        if (readyResult != null) {
            HotResult r = readyResult;
            readyResult = null;
            running = false;
            main.post(() -> cb.onStreamReady(r));
        } else if (failedAll) {
            main.post(() -> cb.onAllFailed("Change your server"));
        }
    }

    static HotResult claimReadyResult() {
        HotResult r = readyResult;
        readyResult = null;
        if (r != null) {
            running = false;
            if (warmPauseTask != null) { main.removeCallbacks(warmPauseTask); warmPauseTask = null; }
            cancelExoStallTimeout();
        }
        return r;
    }

    /** Starts background preloading from Server 1 with automatic failover during the 15-second Ad! */
    static void startForWebIntent(Context ctx, Intent webIntent) {
        if (ctx == null || webIntent == null) return;
        main.post(() -> {
            cancelAllInternal(true, false);
            final int gen = ++sessionGen;
            baseIntent = new Intent(webIntent);
            autoFailover = true;
            running = true;
            failedAll = false;
            readyResult = null;
            queue.clear();
            queueIdx = 0;

            startQueueEnsuringDefaults(gen, webIntent, null, 0, true);
        });
    }

    static String activeGhostKey() {
        return curSite != null ? curSite.ghostKey : Sites.GHOST_SERVERS[0].key;
    }

    /** Switches directly to ANY of the 14 GhostFlix servers by its exact URL parameter (&server=nflix, vidup, videasy, vidfast, vidcore, vidrift, vidstuck, vidqueen, vidly, screenscape, cinezo, playapi, flix, or Direct)! */
    static void switchGhostServer(Context ctx, Intent metaIntent, String ghostKey, String ghostName, boolean allowAutoFailover, ReadyCallback cb) {
        if (ctx == null || metaIntent == null) return;
        final String key = ghostKey == null ? "" : ghostKey.trim();
        final String name = (ghostName == null || ghostName.trim().isEmpty()) ? Sites.ghostServerName(key) : ghostName.trim();
        main.post(() -> {
            cancelAllInternal(true, false);
            final int gen = ++sessionGen;
            baseIntent = new Intent(metaIntent);
            baseIntent.removeExtra("url");
            baseIntent.removeExtra("pageUrl");
            baseIntent.putExtra("site", "GhostFlix");
            baseIntent.putExtra("siteUrl", Sites.GHOSTFLIX_URL);
            baseIntent.putExtra("ghostServer", key);
            autoFailover = allowAutoFailover;
            readyCallback = cb;
            running = true;
            failedAll = false;
            readyResult = null;
            queue.clear();
            queueIdx = 0;

            buildGhostQueue(key, allowAutoFailover);
            if (queue.isEmpty()) {
                markAllFailed(gen);
                return;
            }
            emitStatus("Connecting to " + name + "...", false);
            tryNextServer(gen);
        });
    }

    /** Kept for compatibility — routes directly to GhostFlix default server. */
    static void switchServerDirect(Context ctx, Intent metaIntent, Sites.Site targetSite, int serverNum, boolean allowAutoFailover, ReadyCallback cb) {
        String key = metaIntent != null ? metaIntent.getStringExtra("ghostServer") : "";
        if (key == null) key = Sites.GHOST_SERVERS[0].key;
        switchGhostServer(ctx, metaIntent, key, Sites.ghostServerName(key), allowAutoFailover, cb);
    }

    /** Clicks a clean in-page sub-server (Orion, Vela, Titan, Edge, Prism, Sealx...), Hindi/Multi-Dub source, or quality! */
    static void clickPageOption(String key, String kind, String label, ReadyCallback cb) {
        if (key == null || key.isEmpty()) {
            if (cb != null) main.post(() -> cb.onAllFailed("Option unavailable"));
            return;
        }
        main.post(() -> {
            // FAST PATH: Direct API-harvested stream URL -> 0.2s instant switch!
            StreamCand apiCand = pApiUrls.get(key);
            if (apiCand != null && curSite != null) {
                markOptionActive(key, kind, label);
                HotResult direct = buildHotResultFrom(apiCand);
                if (direct != null) {
                    Runnable ml = pageMenusListener;
                    if (ml != null) ml.run();
                    if (cb != null) cb.onStreamReady(direct);
                    return;
                }
            }

            if (headless == null || sniffer == null || curSite == null) {
                if (cb != null) cb.onAllFailed("Page closed");
                return;
            }
            final int gen = sessionGen;
            kickGen++;
            cancelServerTimeout();
            cancelHandoffWait();
            cancelExoStallTimeout();
            if (warmPauseTask != null) { main.removeCallbacks(warmPauseTask); warmPauseTask = null; }
            if (readyResult != null) { releaseHotPlayer(readyResult); readyResult = null; }

            // CRITICAL: Reset candidate state so the new inner server/dub stream is NEVER blocked by the previous stream's priority!
            bestCand = null;
            deliveredPriority = 0;
            deliveredForSession = false;

            readyCallback = cb;
            running = true;
            failedAll = false;
            autoFailover = false;

            markOptionActive(key, kind, label);
            if (!"q".equals(kind) && !"a".equals(kind)) triedSubKeys.add(key);
            cancelDelayedPause();
            emitStatus("Switching to " + (label == null || label.isEmpty() ? "stream" : label) + "...", false);
            mountWebViewToActiveHost(headless);
            headless.onResume();
            headless.resumeTimers();
            sniffer.fresh();
            String qKey = JSONObject.quote(key);
            String qKind = JSONObject.quote(kind == null ? "s" : kind);
            String qLbl = JSONObject.quote(label == null ? "" : label);
            headless.evaluateJavascript("postMessage({fp:'release'},'*');postMessage({fp:'hgclick',k:" + qKey + ",kind:" + qKind + ",label:" + qLbl + ",d:0},'*');", null);

            final WebView targetWv = headless;
            final int clickKick = ++kickGen;
            main.postDelayed(() -> {
                if (gen != sessionGen || clickKick != kickGen || targetWv != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                kickPlay(gen, targetWv);
            }, 1300L);

            serverTimeoutTask = () -> {
                if (gen != sessionGen || !running || readyResult != null) return;
                Log.w(TAG, "Page option click timed out (" + label + ")");
                pauseHeadlessQuietly();
                running = false;
                if (readyCallback != null) {
                    ReadyCallback rcb = readyCallback;
                    readyCallback = null;
                    rcb.onAllFailed("Unavailable on this source");
                }
            };
            main.postDelayed(serverTimeoutTask, PAGE_CLICK_TIMEOUT_MS);
        });
    }

    private static void markOptionActive(String key, String kind, String label) {
        if ("a".equals(kind)) {
            if (label != null && !label.isEmpty() && curSite != null) {
                audioNoop = "";
                String siteKey = WebActivity.siteOf(String.valueOf(Uri.parse(curSite.url).getHost()));
                App.prefs.edit().putString("siteAudio:" + siteKey, label).apply();
            }
            for (Map.Entry<String, String[]> e : pAudios.entrySet()) {
                e.getValue()[1] = e.getKey().equals(key) ? "1" : "";
            }
        } else if ("q".equals(kind)) {
            for (Map.Entry<String, String[]> e : pQualities.entrySet()) {
                e.getValue()[1] = e.getKey().equals(key) ? "1" : "";
            }
        } else {
            for (Map.Entry<String, String[]> e : pServers.entrySet()) {
                e.getValue()[1] = e.getKey().equals(key) ? "1" : "";
            }
        }
    }

    private static void startQueueEnsuringDefaults(final int gen, final Intent in, final Sites.Site explicitFirst, final int explicitNum, final boolean initialLoadingMsg) {
        String startKey = in.getStringExtra("ghostServer");
        if (startKey == null) startKey = Sites.GHOST_SERVERS[0].key;
        buildGhostQueue(startKey, autoFailover);
        if (queue.isEmpty()) {
            markAllFailed(gen);
            return;
        }
        emitStatus((initialLoadingMsg ? "Loading " : "Connecting to ") + queue.get(0).name + "...", false);
        tryNextServer(gen);
    }

    /** Builds the pure GhostFlix-only queue across ALL 14 exact GhostFlix servers (ZERO other external sites!). */
    private static void buildGhostQueue(String firstKey, boolean includeFailovers) {
        queue.clear();
        String want = firstKey == null ? "" : firstKey.trim();
        int firstIdx = Sites.ghostServerIndex(want);
        Sites.GhostServer g0 = Sites.GHOST_SERVERS[firstIdx];
        queue.add(new TargetServer(g0.name, Sites.GHOSTFLIX_URL, firstIdx + 1, g0.key));

        if (includeFailovers) {
            for (int i = 0; i < Sites.GHOST_SERVERS.length && queue.size() < MAX_AUTO_SERVERS; i++) {
                if (i == firstIdx) continue;
                Sites.GhostServer gs = Sites.GHOST_SERVERS[i];
                queue.add(new TargetServer(gs.name, Sites.GHOSTFLIX_URL, i + 1, gs.key));
            }
        }
    }

    private static void tryNextServer(final int gen) {
        if (gen != sessionGen) return;
        kickGen++;
        destroyHeadless();
        cancelServerTimeout();
        cancelHandoffWait();

        if (queueIdx >= queue.size()) {
            markAllFailed(gen);
            return;
        }

        curSite = queue.get(queueIdx);
        curServerNum = curSite.num;
        queueIdx++;

        cancelDelayedPause();
        pServers.clear();
        pQualities.clear();
        pAudios.clear();
        pApiUrls.clear();
        triedSubKeys.clear();
        deepScanning = true;
        scanGen = 0;
        serversGen = 0;
        qualitiesGen = 0;
        scanDone = false;
        bestCand = null;
        deliveredPriority = 0;
        deliveredForSession = false;
        curPageUrl = "";
        curPageTitle = "";
        audioTriedAt = "";
        audioNoop = "";
        retriedWarpFlip = false;
        pendingEpAfterLoad = null;
        holdForEpisode = false;
        episodeFound = false;
        curPoster = baseIntent != null ? String.valueOf(baseIntent.getStringExtra("poster")) : "";
        if ("null".equals(curPoster)) curPoster = "";

        Runnable ml = pageMenusListener;
        if (ml != null) main.post(ml);

        emitStatus(queueIdx == 1
            ? ("Connecting to " + curSite.name + "...")
            : ("Auto-switching to " + curSite.name + "..."), false);

        final TargetServer site = curSite;
        final Intent in = baseIntent;
        App.io.execute(() -> {
            ResolvedTarget rt = resolveTargetUrl(site, in);
            main.post(() -> {
                if (gen != sessionGen) return;
                loadInHeadless(gen, site, rt);
            });
        });
    }

    private static final class ResolvedTarget {
        String url;
        boolean needsSearch;
        int epSeason, epNumber;
        boolean needPressEpisode;
    }

    private static ResolvedTarget resolveTargetUrl(TargetServer site, Intent in) {
        ResolvedTarget out = new ResolvedTarget();
        out.url = Sites.GHOSTFLIX_URL;
        if (in == null) return out;

        String imdb = String.valueOf(in.getStringExtra("imdb"));
        if ("null".equals(imdb)) imdb = "";
        String tmdb = String.valueOf(in.getStringExtra("tmdb"));
        if ("null".equals(tmdb)) tmdb = "";
        String name = Home.cleanDisplayTitle(in.getStringExtra("name"));
        if (name.isEmpty()) name = Home.cleanDisplayTitle(in.getStringExtra("title"));
        boolean isSeries = in.getBooleanExtra("series", false) || in.getIntExtra("episode", 0) > 0;
        int season = in.getIntExtra("season", 0);
        int ep = in.getIntExtra("episode", 0);

        // Extract TMDB ID from a resumed GhostFlix URL if present (e.g. ghostflix.st/play?id=1153576&type=movie...)
        String origUrl = in.getStringExtra("url");
        if ((tmdb.isEmpty() || !tmdb.matches("\\d+")) && origUrl != null && origUrl.contains("ghostflix") && origUrl.contains("id=")) {
            try {
                Uri ou = Uri.parse(origUrl);
                String qid = ou.getQueryParameter("id");
                if (qid != null && qid.matches("\\d+")) {
                    tmdb = qid;
                    in.putExtra("tmdb", tmdb);
                }
                String qt = ou.getQueryParameter("type");
                if ("tv".equalsIgnoreCase(qt)) isSeries = true;
                String qs = ou.getQueryParameter("season"), qe = ou.getQueryParameter("episode");
                if (qs != null && qs.matches("\\d+") && season <= 0) season = Integer.parseInt(qs);
                if (qe != null && qe.matches("\\d+") && ep <= 0) ep = Integer.parseInt(qe);
            } catch (Throwable ignored) { }
        }

        // Auto-resolve TMDB ID from IMDb ID or title name so GhostFlix URL ALWAYS has the exact numeric TMDB ID!
        if (tmdb.isEmpty() || !tmdb.matches("\\d+")) {
            int tid = HannuTmdb.resolveTmdbId(imdb, "", name, isSeries);
            if (tid > 0) {
                tmdb = String.valueOf(tid);
                in.putExtra("tmdb", tmdb);
            }
        }

        String ghostUrl = Sites.ghostflixPlayUrl(tmdb, isSeries, Math.max(1, season), Math.max(1, ep), site.ghostKey);
        if (ghostUrl != null) {
            out.url = ghostUrl;
        } else {
            out.url = Sites.GHOSTFLIX_URL;
            out.needsSearch = !name.isEmpty();
        }
        Log.i(TAG, "GhostFlix [" + site.name + " | key=" + site.ghostKey + "] -> " + out.url);
        return out;
    }

    private static void scheduleTimeout(final int gen, long ms) {
        cancelServerTimeout();
        final boolean canFlipHalfway = !autoFailover && !retriedWarpFlip && Warp.state == Warp.State.ON && ms >= 16000L;
        final long wait = canFlipHalfway ? 9000L : ms;
        serverTimeoutTask = () -> {
            if (gen != sessionGen || !running || readyResult != null) return;
            if (canFlipHalfway && !retriedWarpFlip && headless != null && bestCand == null && (sniffer == null || !sniffer.has())) {
                retriedWarpFlip = true;
                curUsingWarp = !curUsingWarp;
                String nm = curSite != null ? curSite.name : "Server";
                Log.i(TAG, "GhostFlix [" + nm + "] slow -> retrying with WARP=" + curUsingWarp);
                emitStatus("Retrying " + nm + (curUsingWarp ? " (WARP)..." : " (Direct)..."), false);
                final WebView wv = headless;
                final String reloadUrl = !curPageUrl.isEmpty() ? curPageUrl : (curSite != null ? curSite.url : Sites.GHOSTFLIX_URL);
                Warp.route(curUsingWarp, () -> {
                    if (gen == sessionGen && wv == headless && running) {
                        wv.loadUrl(reloadUrl);
                        scheduleTimeout(gen, ms - wait);
                    }
                });
                return;
            }
            Log.w(TAG, "Server " + curServerNum + " timed out (" + wait + "ms)");
            tryNextServer(gen);
        };
        main.postDelayed(serverTimeoutTask, wait);
    }

    private static void loadInHeadless(final int gen, final TargetServer site, final ResolvedTarget rt) {
        if (gen != sessionGen || App.app == null) return;
        try {
            final Sniffer localSniffer = sniffer = new Sniffer(
                () -> {
                    if (gen != sessionGen || headless == null) return;
                    scanDone = false;
                    scanGen++;
                    headless.evaluateJavascript("postMessage({fp:'hgscan',gen:" + scanGen + "},'*')", null);
                },
                () -> {
                    if (gen != sessionGen || holdForEpisode || !running) return;
                    // Wait up to 950ms if we haven't captured a Master Playlist (prio >= 80) yet so multi-audio Master beats video-only 720p variant!
                    StreamCand bc = bestCand;
                    if (bc != null && bc.priority >= 80) {
                        onStreamCaptured(gen);
                    } else {
                        cancelHandoffWait();
                        handoffWaiting = true;
                        handoffTask = () -> {
                            handoffWaiting = false;
                            if (gen == sessionGen && running && !holdForEpisode) onStreamCaptured(gen);
                        };
                        main.postDelayed(handoffTask, 600L);
                    }
                }
            );

            String titleName = baseIntent != null ? Home.cleanDisplayTitle(baseIntent.getStringExtra("name")) : "";
            if (titleName.isEmpty() && baseIntent != null) titleName = Home.cleanDisplayTitle(baseIntent.getStringExtra("title"));
            pendingQuery = rt.needsSearch ? titleName : null;
            pendingPick = pendingQuery;
            searchTries = 0;
            pendingEpAfterLoad = rt.needPressEpisode ? new int[]{rt.epSeason, rt.epNumber} : null;
            holdForEpisode = rt.needPressEpisode;

            // Create WebView with AppTheme ContextThemeWrapper wrapped in MutableContextWrapper (100% WebActivity parity!)
            Context baseCtx = (activeHost != null && activeHost.getContext() != null)
                ? activeHost.getContext()
                : new ContextThemeWrapper(App.app, R.style.AppTheme);
            headlessCtx = new MutableContextWrapper(baseCtx);
            WebView wv = headless = new WebView(headlessCtx);

            // 100% IDENTICAL WebSettings to AnantPlay's WebActivity!
            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setSupportMultipleWindows(true);
            s.setBuiltInZoomControls(true);
            s.setDisplayZoomControls(false);
            s.setLoadsImagesAutomatically(true);
            s.setBlockNetworkImage(false);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            if (Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(true);
            s.setUserAgentString(AdWebHelper.cleanChromeUa(s.getUserAgentString()));
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(wv, true);

            // Register bridge BEFORE document-start frame.js (exact WebActivity order!)
            wv.addJavascriptInterface(new HeadlessBridge(gen, localSniffer), "AnantPlay");

            try { frameHook = GHOST_HOOK_JS + "\nwindow.__apLate=" + Sites.lateHosts() + ";" + Sites.readAll(App.app.getAssets().open("frame.js")); }
            catch (IOException ignored) { frameHook = GHOST_HOOK_JS; }
            if (frameHook != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(wv, frameHook, Collections.singleton("*"));
            }

            // 100% AnantPlay WebActivity WebChromeClient parity (EME/DRM permissions, JS dialogs, smart same-site window.open!)
            wv.setWebChromeClient(new WebChromeClient() {
                @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                    cb.invoke(origin, false, false);
                }

                @Override public void onPermissionRequest(PermissionRequest r) {
                    List<String> ok = new ArrayList<>();
                    for (String res : r.getResources()) {
                        if (!res.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                            && !res.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                            ok.add(res);
                        }
                    }
                    if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
                }

                @Override public boolean onJsAlert(WebView v, String url, String message, JsResult r) {
                    r.confirm();
                    return true;
                }

                @Override public boolean onJsConfirm(WebView v, String url, String message, JsResult r) {
                    r.confirm();
                    return true;
                }

                @Override public boolean onJsPrompt(WebView v, String url, String message, String def, JsPromptResult r) {
                    r.cancel();
                    return true;
                }

                @Override public boolean onJsBeforeUnload(WebView v, String url, String message, JsResult r) {
                    r.confirm();
                    return true;
                }

                @Override public Bitmap getDefaultVideoPoster() {
                    return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
                }

                @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                    WebView probe = new WebView(App.app);
                    final boolean[] done = {false};
                    Runnable kill = () -> { try { probe.destroy(); } catch (Throwable ignored) { } };
                    probe.setWebViewClient(new WebViewClient() {
                        void handle(String u) {
                            if (done[0] || u == null || u.startsWith("about:")) return;
                            done[0] = true;
                            main.post(kill);
                            if (gen != sessionGen || !running || headless == null) return;
                            // Open legitimate same-site player windows here; drop 3rd-party ad pop-unders!
                            if (u.matches("(?i)https?://.+")
                                && (WebActivity.sameSite(u, site.url) || WebActivity.sameSite(u, curPageUrl))
                                && !(AdBlock.enabled() && AdBlock.blocked(String.valueOf(Uri.parse(u).getHost())))) {
                                main.post(() -> { if (gen == sessionGen && running && headless != null) headless.loadUrl(u); });
                            }
                        }
                        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { handle(r.getUrl().toString()); return true; }
                        @Override public void onPageStarted(WebView v, String u, Bitmap fav) { handle(u); v.stopLoading(); }
                    });
                    ((WebView.WebViewTransport) resultMsg.obj).setWebView(probe);
                    resultMsg.sendToTarget();
                    main.postDelayed(() -> { if (!done[0]) { done[0] = true; kill.run(); } }, 2500);
                    return true;
                }
            });

            wv.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    String u = r.getUrl().toString();
                    String scheme = String.valueOf(r.getUrl().getScheme()).toLowerCase(Locale.ROOT);
                    // 100% AnantPlay WebActivity parity: allow about:/data:/blob:/javascript: schemes!
                    if (scheme.matches("about|data|blob|javascript")) return false;
                    if (!r.isForMainFrame()) return false;
                    if (scheme.matches("https?")) {
                        return !(r.isRedirect() || WebActivity.sameSite(u, v.getUrl()) || WebActivity.sameSite(u, site.url) || WebActivity.sameSite(u, curPageUrl));
                    }
                    return true;
                }

                @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                    if (gen != sessionGen) return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                    String u = r.getUrl().toString();
                    Map<String, String> hdrs = r.getRequestHeaders();
                    String lowU = u.toLowerCase(Locale.ROOT);
                    // NEVER feed audio-only or subtitle playlists as main video!
                    boolean audioOnlyUrl = lowU.contains("/audio") || lowU.contains("audio_") || lowU.contains("tracks-a") || lowU.contains("_audio") || lowU.contains("only-audio");
                    if (!audioOnlyUrl) {
                        localSniffer.request(u, hdrs);
                        String path = Sniffer.path(u).toLowerCase(Locale.ROOT);
                        String ref = WebActivity.header(hdrs, "Referer");
                        String orig = WebActivity.header(hdrs, "Origin");
                        boolean isAsset = path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".png") || path.endsWith(".jpg")
                            || path.endsWith(".jpeg") || path.endsWith(".webp") || path.endsWith(".svg") || path.endsWith(".woff")
                            || path.endsWith(".woff2") || path.endsWith(".vtt") || path.endsWith(".srt") || path.endsWith(".ts")
                            || path.endsWith(".m4s") || path.endsWith(".key") || path.endsWith(".wasm");
                        if (!isAsset) {
                            boolean isHlsUrl = path.endsWith(".m3u8") || path.endsWith(".m3u") || lowU.contains(".m3u8?")
                                || lowU.contains("%2em3u8") || lowU.contains("m3u8-proxy") || (lowU.contains("m3u8") && !lowU.contains(".html"));
                            boolean isDashUrl = path.endsWith(".mpd") || lowU.contains(".mpd?") || lowU.contains("%2empd");
                            if (isHlsUrl) {
                                boolean isVariant = lowU.contains("720p") || lowU.contains("1080p") || lowU.contains("480p") || lowU.contains("360p")
                                    || lowU.contains("tracks-v") || lowU.contains("video_") || lowU.contains("/video/") || lowU.contains("chunklist");
                                boolean isMaster = !isVariant && (lowU.contains("master") || lowU.contains("playlist") || lowU.contains("manifest") || lowU.contains("index"));
                                int prio = isMaster ? 72 : (isVariant ? 25 : 55);
                                considerCandidate(gen, new StreamCand(u, "hls", prio, ref, orig, hdrs));
                            } else if (isDashUrl) {
                                considerCandidate(gen, new StreamCand(u, "dash", 90, ref, orig, hdrs));
                            } else if (path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mkv") || path.endsWith(".webm")) {
                                if (!lowU.contains("preview") && !lowU.contains("trailer") && !lowU.contains("intro") && !lowU.contains("ad")) {
                                    considerCandidate(gen, new StreamCand(u, "mp4", 44, ref, orig, hdrs));
                                }
                            }
                        }
                    }
                    // In hidden headless extraction WebView, ONLY block pure ad/popunder networks so ALL 14 GhostFlix embed servers load cleanly!
                    String host = r.getUrl().getHost();
                    if (host == null || r.isForMainFrame() || !isPureAdHost(host)) {
                        return null;
                    }
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                }

                @Override public void onPageStarted(WebView v, String u, Bitmap fav) {
                    if (gen != sessionGen || v != headless) return;
                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                }

                @Override public void doUpdateVisitedHistory(WebView v, String u, boolean reload) {
                    if (gen != sessionGen) return;
                    curPageUrl = u;
                    localSniffer.page(u);
                }

                @Override public void onPageFinished(WebView v, String u) {
                    if (gen != sessionGen || v != headless || !running) return;
                    curPageUrl = u;
                    curPageTitle = String.valueOf(v.getTitle());

                    // Cloudflare WARP block check (100% identical to WebActivity.cloudflareCheck!)
                    String key = WebActivity.siteOf(String.valueOf(Uri.parse(site.url).getHost()));
                    if (curPageTitle.startsWith("Attention Required") && !Warp.bypassed(key) && Warp.state == Warp.State.ON) {
                        Log.i(TAG, "Server " + curServerNum + " Cloudflare WARP block -> retrying DIRECT!");
                        Warp.setBypassed(key, true);
                        curUsingWarp = false;
                        Warp.route(false, () -> { if (gen == sessionGen && v == headless) v.reload(); });
                        return;
                    }
                    // Cloudflare Turnstile JS verification page -> wait patiently for redirect, do NOT kickPlay early!
                    if (curPageTitle.startsWith("Just a moment")) {
                        emitStatus("Verifying Server " + curServerNum + "...", false);
                        scheduleTimeout(gen, autoFailover ? 12000L : 22000L);
                        return;
                    }
                    String lowT = curPageTitle.toLowerCase(Locale.ROOT);
                    if (autoFailover && (lowT.contains("404 not found") || lowT.contains("403 forbidden") || lowT.contains("access denied"))) {
                        Log.w(TAG, "Server " + curServerNum + " returned " + curPageTitle + " -> switching!");
                        tryNextServer(gen);
                        return;
                    }

                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                    emitStatus("Loading stream on " + site.name + "...", false);

                    String q = pendingQuery;
                    if (q != null && searchTries++ < 4) {
                        runAutoSearch(v, q, false);
                    } else if (pendingPick != null && searchTries++ < 8) {
                        runAutoSearch(v, pendingPick, true);
                    } else if (pendingEpAfterLoad != null) {
                        int[] ep = pendingEpAfterLoad;
                        pendingEpAfterLoad = null;
                        main.postDelayed(() -> pressEpisode(gen, v, ep[0], ep[1]), 2200);
                    } else {
                        kickPlay(gen, v);
                    }
                }

                @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                    if (gen != sessionGen || !r.isForMainFrame() || !running) return;
                    if (String.valueOf(e.getDescription()).contains("ERR_ABORTED")) return;
                    // Auto-flip WARP route ONCE on Indian ISP / WARP connection errors before failing!
                    if (!retriedWarpFlip && Warp.state == Warp.State.ON) {
                        retriedWarpFlip = true;
                        curUsingWarp = !curUsingWarp;
                        Log.i(TAG, "Server " + curServerNum + " error (" + e.getDescription() + ") -> retrying with WARP=" + curUsingWarp);
                        Warp.route(curUsingWarp, () -> { if (gen == sessionGen && v == headless && running) v.loadUrl(rt.url); });
                        return;
                    }
                    Log.w(TAG, "Server " + curServerNum + " network error (" + e.getDescription() + ") -> next");
                    tryNextServer(gen);
                }

                @Override public void onReceivedSslError(WebView v, SslErrorHandler h, SslError err) {
                    h.proceed();
                }
            });

            // Mount into real full-screen window host BEFORE loading!
            mountWebViewToActiveHost(wv);

            // Wait for WARP to settle AND apply route BEFORE calling wv.loadUrl() (100% identical to WebActivity!)
            final String siteKey = WebActivity.siteOf(String.valueOf(Uri.parse(site.url).getHost()));
            Warp.whenSettled(() -> {
                if (gen != sessionGen || wv != headless) return;
                curUsingWarp = !Warp.bypassed(siteKey);
                Warp.route(curUsingWarp, () -> {
                    if (gen != sessionGen || wv != headless) return;
                    wv.loadUrl(rt.url);

                    long waitMs = autoFailover
                        ? (rt.needsSearch ? AUTO_SEARCH_TIMEOUT_MS : AUTO_SERVER_TIMEOUT_MS)
                        : (rt.needsSearch ? MANUAL_SEARCH_TIMEOUT_MS : MANUAL_SERVER_TIMEOUT_MS);
                    scheduleTimeout(gen, waitMs);
                });
            });
        } catch (Throwable t) {
            Log.e(TAG, "loadInHeadless error", t);
            tryNextServer(gen);
        }
    }

    private static void pressEpisode(final int gen, final WebView v, int season, int ep) {
        if (gen != sessionGen || v != headless) return;
        episodeFound = false;
        v.evaluateJavascript("postMessage({fp:'episode',s:" + season + ",e:" + ep + "},'*')", null);
        main.postDelayed(() -> {
            if (gen != sessionGen || v != headless || episodeFound) return;
            holdForEpisode = false;
            if (sniffer != null && sniffer.has()) onStreamCaptured(gen);
            else kickPlay(gen, v);
        }, 7000);
    }

    private static void runAutoSearch(WebView v, String q, boolean pickOnly) {
        try {
            String yr = baseIntent != null ? String.valueOf(baseIntent.getStringExtra("year")) : "";
            java.util.regex.Matcher y = java.util.regex.Pattern.compile("\\d{4}").matcher(yr);
            v.evaluateJavascript(Sites.readAll(App.app.getAssets().open("autosearch.js"))
                + "(" + JSONObject.quote(q) + "," + JSONObject.quote(y.find() ? y.group() : "") + "," + pickOnly + ")", null);
        } catch (Throwable ignored) { }
    }

    /**
     * Pure AnantPlay-Parity Play Trigger:
     * 1. Sends ONLY `postMessage({fp:'play'},'*')` (handled cleanly by assets/frame.js in ALL frames & cross-origin iframes)
     *    + safe `<video>.play()` — NEVER clicks generic navbar `<button>` elements!
     * 2. Late fallback (only if no stream captured by 4.8s / 10.2s): locates the EXACT bounding rect of the largest visible
     *    `<video>` or `<iframe>` player and dispatches a genuine trusted MotionEvent tap at its exact dead-center!
     */
    private static void kickPlay(final int gen, final WebView v) {
        final int myKick = ++kickGen;
        final String safePlayJs =
            "(function(){try{"
            + "postMessage({fp:'play'},'*');"
            + "postMessage({fp:'hgplay'},'*');"
            + "var fs=document.querySelectorAll('iframe');"
            + "for(var f=0;f<fs.length;f++){try{fs[f].contentWindow.postMessage({fp:'play'},'*');fs[f].contentWindow.postMessage({fp:'hgplay'},'*');}catch(e){}}"
            + "var vids=document.querySelectorAll('video');"
            + "for(var i=0;i<vids.length;i++){try{vids[i].muted=true;vids[i].play().catch(function(){});}catch(e){}}"
            + "}catch(e){}})()";

        for (long d : new long[]{350, 1100, 2400, 4500, 7500, 11000}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                try {
                    if (frameHook != null && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        v.evaluateJavascript(frameHook, null);
                    }
                    v.evaluateJavascript(safePlayJs, null);
                } catch (Throwable ignored) { }
            }, d);
        }

        // Precision player-only tap fallback (NEVER taps navbar, menus, or random page coordinates!)
        for (long tapAt : new long[]{1600, 3800, 7000}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                tapLargestPlayerFrame(gen, myKick, v);
            }, tapAt);
        }

        // Mid-load inner-server discovery (4.2s): if embed loaded its UI (e.g. VidStuck Andromeda stalled) without starting video yet,
        // scan its inner servers early & auto-click the best untried working server (Orion / Multi Audio / Hindi / Atlas) at 7.5s & 12.0s!
        main.postDelayed(() -> {
            if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || bestCand != null) return;
            try {
                int g = ++scanGen;
                v.evaluateJavascript("postMessage({fp:'hgscan',gen:" + g + ",d:0},'*');", null);
            } catch (Throwable ignored) { }
        }, 4200L);

        for (long tryAt : new long[]{7500L, 12000L}) {
            main.postDelayed(() -> {
                if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || bestCand != null || pServers.isEmpty()) return;
                String[] pick = bestUntriedInnerServer();
                if (pick == null) return;
                triedSubKeys.add(pick[0]);
                Log.i(TAG, "Mid-load auto-trying inner server: " + pick[1]);
                emitStatus("Trying " + pick[1] + "...", false);
                try {
                    v.evaluateJavascript("postMessage({fp:'hgclick',k:" + JSONObject.quote(pick[0])
                        + ",kind:'s',label:" + JSONObject.quote(pick[1]) + ",d:0},'*');", null);
                } catch (Throwable ignored) { }
            }, tryAt);
        }
    }

    private static String[] bestUntriedInnerServer() {
        String[] fallback = null;
        for (Map.Entry<String, String[]> e : pServers.entrySet()) {
            String k = e.getKey();
            String[] v = e.getValue();
            if (v == null || v[0] == null || v[0].isEmpty() || triedSubKeys.contains(k)) continue;
            if (!v[1].isEmpty()) { triedSubKeys.add(k); continue; }   // already active and stalled
            String low = v[0].toLowerCase(Locale.ROOT);
            if (low.contains("hindi") || low.contains("multi audio") || low.contains("orion")) return new String[]{k, v[0]};
            if (fallback == null) fallback = new String[]{k, v[0]};
        }
        return fallback;
    }

    private static void tapLargestPlayerFrame(final int gen, final int myKick, final WebView v) {
        final String findPlayerJs =
            "(function(){try{"
            + "var best=null,area=0;"
            + "var els=document.querySelectorAll('video,iframe');"
            + "for(var i=0;i<els.length;i++){"
            + "  var r=els[i].getBoundingClientRect();"
            + "  if(r.width>=200&&r.height>=120&&r.bottom>60&&r.top<window.innerHeight){"
            + "    var a=r.width*r.height; if(a>area){area=a; best=r;}"
            + "  }"
            + "}"
            + "if(!best) return '';"
            + "var sx=(best.left+best.width*0.5)/Math.max(1,window.innerWidth);"
            + "var sy=(best.top+best.height*0.5)/Math.max(1,window.innerHeight);"
            + "return sx.toFixed(4)+','+sy.toFixed(4);"
            + "}catch(e){return '';}})()";
        try {
            v.evaluateJavascript(findPlayerJs, res -> {
                if (gen != sessionGen || myKick != kickGen || v != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                if (res == null) return;
                String clean = res.replace("\"", "").trim();
                if (!clean.contains(",")) return;
                try {
                    String[] p = clean.split(",");
                    float sx = Float.parseFloat(p[0]), sy = Float.parseFloat(p[1]);
                    if (sx <= 0.02f || sx >= 0.98f || sy <= 0.05f || sy >= 0.95f) return;
                    int w = v.getWidth(), h = v.getHeight();
                    if (w < 100 || h < 100) return;
                    float cx = w * sx, cy = h * sy;
                    long now = SystemClock.uptimeMillis();
                    MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0);
                    MotionEvent up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, cx, cy, 0);
                    try {
                        v.dispatchTouchEvent(down);
                        v.dispatchTouchEvent(up);
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                } catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }

    /** Exact WebActivity.tryPreferredAudio() parity: auto-picks preferred Hindi/English/Dub audio if offered by the page! */
    private static boolean tryPreferredAudio(final int gen) {
        if (curSite == null || headless == null || pAudios.size() < 2) return false;
        String siteKey = WebActivity.siteOf(String.valueOf(Uri.parse(curSite.url).getHost()));
        String picked = App.prefs.getString("siteAudio:" + siteKey, "");
        if (picked.isEmpty()) {
            for (String[] v : pAudios.values()) {
                if (PlayerActivity.preferredLanguage(v[0])) { picked = v[0]; break; }
            }
        }
        final String want = picked;
        if (want.isEmpty() || curPageUrl.equals(audioTriedAt) || want.equals(audioNoop)) return false;
        audioTriedAt = curPageUrl;
        String wantKey = null, nowKey = null;
        for (Map.Entry<String, String[]> e : pAudios.entrySet()) {
            if (e.getValue()[0].equalsIgnoreCase(want)) wantKey = e.getKey();
            if (!e.getValue()[1].isEmpty()) nowKey = e.getKey();
        }
        if (wantKey == null || wantKey.equals(nowKey)) return false;
        cancelHandoffWait();
        if (sniffer != null) sniffer.switching();
        String[] wantVal = pAudios.get(wantKey);
        headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(wantKey) + ",kind:'a',label:" + JSONObject.quote(wantVal == null ? "" : wantVal[0]) + "},'*')", null);
        final String backKey = nowKey;
        main.postDelayed(() -> {
            if (gen != sessionGen || !running || (sniffer != null && sniffer.has())) return;
            if (backKey != null && headless != null) {
                String[] bv = pAudios.get(backKey);
                headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(backKey) + ",kind:'a',label:" + JSONObject.quote(bv == null ? "" : bv[0]) + "},'*')", null);
            } else {
                audioNoop = want;
            }
            if (sniffer != null) sniffer.unswitch();
        }, 3200L);
        return true;
    }

    private static void pauseHeadlessQuietly() {
        if (headless == null) return;
        try {
            headless.evaluateJavascript("postMessage({fp:'pause',hold:1},'*');document.querySelectorAll('video,audio').forEach(function(m){try{m.pause();m.muted=true;}catch(e){}});", null);
            headless.onPause();
        } catch (Throwable ignored) { }
    }

    /** Records a stream candidate; higher priority (e.g. Multi-Audio Master HLS=100) ALWAYS wins & NEVER gets overwritten by a 720p video-only variant! */
    private static void considerCandidate(final int gen, final StreamCand cand) {
        if (gen != sessionGen || cand == null || cand.url == null || cand.url.isEmpty()) return;
        main.post(() -> {
            if (gen != sessionGen) return;
            StreamCand prev = bestCand;
            boolean isUpgrade = prev == null || cand.priority > prev.priority
                || (cand.priority == prev.priority && prev.url.startsWith("file://") && cand.url.startsWith("http"));
            if (!isUpgrade) return;
            bestCand = cand;
            Log.i(TAG, "Candidate accepted [prio=" + cand.priority + ", mime=" + cand.mime + "]: " + cand.url);

            // If we already handed off a lower-priority variant (e.g. video-only 720p) and the REAL Multi-Audio Master arrived slightly later, hot-upgrade PlayerActivity!
            if (deliveredForSession && !running && cand.priority >= 80 && cand.priority > deliveredPriority) {
                HotResult up = buildHotResultFrom(cand);
                if (up != null) {
                    deliveredPriority = cand.priority;
                    if (readyResult != null) {
                        releaseHotPlayer(readyResult);
                        readyResult = up;
                        prewarmExoPlayer(gen, up);
                    } else if (masterUpgradeListener != null) {
                        Log.i(TAG, "Upgrading active player to Multi-Audio Master Playlist!");
                        masterUpgradeListener.onMasterUpgrade(up);
                    }
                }
                return;
            }

            if (!running || holdForEpisode || readyResult != null) return;
            if (cand.priority >= 80) {
                cancelHandoffWait();
                onStreamCaptured(gen);
            } else if (!handoffWaiting) {
                handoffWaiting = true;
                handoffTask = () -> {
                    handoffWaiting = false;
                    if (gen == sessionGen && running && !holdForEpisode && readyResult == null) onStreamCaptured(gen);
                };
                main.postDelayed(handoffTask, 600L);
            }
        });
    }

    /** Materializes a JS-created Blob #EXTM3U playlist into a local cache file with absolute URLs so ExoPlayer plays it natively! */
    private static String materializeBlobM3u8(int gen, String text, String basePageUrl) {
        if (App.app == null || text == null || !text.trim().startsWith("#EXTM3U")) return null;
        try {
            java.net.URI baseUri = (basePageUrl != null && basePageUrl.startsWith("http")) ? new java.net.URI(basePageUrl) : null;
            StringBuilder out = new StringBuilder(text.length() + 512);
            java.util.regex.Pattern uriAttr = java.util.regex.Pattern.compile("URI=\"([^\"]+)\"");
            for (String rawLine : text.split("\\r?\\n")) {
                String line = rawLine.trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("#")) {
                    if (baseUri != null && line.contains("URI=\"")) {
                        java.util.regex.Matcher m = uriAttr.matcher(line);
                        StringBuffer sb = new StringBuffer();
                        while (m.find()) {
                            String u = m.group(1);
                            if (u != null && !u.startsWith("http://") && !u.startsWith("https://") && !u.startsWith("data:")) {
                                try { u = baseUri.resolve(u).toString(); } catch (Throwable ignored) { }
                            }
                            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement("URI=\"" + u + "\""));
                        }
                        m.appendTail(sb);
                        line = sb.toString();
                    }
                    out.append(line).append('\n');
                } else {
                    if (baseUri != null && !line.startsWith("http://") && !line.startsWith("https://")) {
                        try { line = baseUri.resolve(line).toString(); } catch (Throwable ignored) { }
                    }
                    out.append(line).append('\n');
                }
            }
            java.io.File f = new java.io.File(App.app.getCacheDir(), "ghost_master_" + gen + "_" + (++blobSeq) + ".m3u8");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                fos.write(out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return Uri.fromFile(f).toString();
        } catch (Throwable t) {
            Log.w(TAG, "materializeBlobM3u8 failed: " + t.getMessage());
            return null;
        }
    }

    private static HotResult buildHotResultFrom(StreamCand cand) {
        if (cand == null || cand.url == null || cand.url.isEmpty()) return null;
        Map<String, String> hd = new HashMap<>();
        String ua = headless != null ? headless.getSettings().getUserAgentString() : AdWebHelper.cleanChromeUa(null);
        hd.put("User-Agent", ua);
        String ref = cand.referer;
        if (ref == null || ref.isEmpty()) ref = WebActivity.header(cand.headers, "Referer");
        String origin = cand.origin;
        if (origin == null || origin.isEmpty()) origin = WebActivity.header(cand.headers, "Origin");
        if (ref == null || ref.isEmpty()) ref = !curPageUrl.isEmpty() ? curPageUrl : (curSite != null ? curSite.url : null);
        if (ref != null && ref.startsWith("http")) hd.put("Referer", ref);
        if ((origin == null || origin.isEmpty()) && ref != null && ref.startsWith("http") && cand.url.startsWith("http")
            && !WebActivity.originOf(ref).equals(WebActivity.originOf(cand.url))) {
            origin = WebActivity.originOf(ref);
        }
        if (origin != null && origin.startsWith("http")) hd.put("Origin", origin);

        String gKey = curSite != null ? curSite.ghostKey : "";
        String gName = curSite != null ? curSite.name : "Direct";
        boolean isDash = "dash".equals(cand.mime) || Sniffer.path(cand.url).toLowerCase(Locale.ROOT).endsWith(".mpd");
        ArrayList<String> subs = sniffer != null ? new ArrayList<>(sniffer.subtitles()) : new ArrayList<>();
        return new HotResult(
            cand.url, isDash, cand.mime, new JSONObject(hd).toString(), subs,
            "GhostFlix",
            Sites.GHOSTFLIX_URL,
            curPageTitle, curPageUrl, curPoster, curServerNum, gKey, gName,
            pServers, pQualities, pAudios
        );
    }

    private static void onStreamCaptured(final int gen) {
        if (gen != sessionGen || !running || readyResult != null) return;
        StreamCand chosen = bestCand;
        Sniffer.Hit h = sniffer != null ? sniffer.lastSeen() : null;
        if (chosen == null && h != null && h.url != null && !h.url.isEmpty()) {
            String low = h.url.toLowerCase(Locale.ROOT);
            String m = h.dash ? "dash" : (Sniffer.path(low).endsWith(".mp4") ? "mp4" : Sniffer.path(low).endsWith(".flv") ? "flv" : "hls");
            chosen = new StreamCand(h.url, m, h.dash ? 88 : 40, WebActivity.header(h.headers, "Referer"), WebActivity.header(h.headers, "Origin"), h.headers);
        }
        if (chosen == null || chosen.url == null || chosen.url.isEmpty()) return;
        if (sniffer != null && h != null) sniffer.handedOff(h);
        deliveredForSession = true;
        deliveredPriority = chosen.priority;
        kickGen++;
        cancelServerTimeout();
        cancelHandoffWait();

        try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }

        String gName = curSite != null ? curSite.name : "Direct";
        HotResult res = buildHotResultFrom(chosen);
        if (res == null) return;

        for (Map.Entry<String, String[]> e : pServers.entrySet()) {
            if (e.getValue() != null && !e.getValue()[1].isEmpty()) triedSubKeys.add(e.getKey());
        }
        // Pause/mute hidden <video> IMMEDIATELY (zero double audio), keep JS alive briefly to cleanly probe inner embed servers & multi-dubs!
        cancelDelayedPause();
        if (headless != null) {
            deepScanning = true;
            try {
                headless.evaluateJavascript("postMessage({fp:'pause',hold:1},'*');document.querySelectorAll('video,audio').forEach(function(m){try{m.pause();m.muted=true;}catch(e){}});", null);
            } catch (Throwable ignored) { }
            final WebView scanWv = headless;
            final int g1 = ++scanGen;
            main.postDelayed(() -> {
                if (gen != sessionGen || scanWv != headless) return;
                try {
                    scanWv.evaluateJavascript("postMessage({fp:'hgscan',gen:" + g1 + ",d:0},'*');", null);
                } catch (Throwable ignored) { }
            }, 300L);
            main.postDelayed(() -> {
                if (gen != sessionGen || scanWv != headless || running) return;
                int g2 = ++scanGen;
                try {
                    scanWv.evaluateJavascript("postMessage({fp:'hgscan',gen:" + g2 + ",d:0},'*');", null);
                } catch (Throwable ignored) { }
            }, 1900L);
            delayedPauseTask = () -> {
                if (gen == sessionGen && !running) {
                    deepScanning = false;
                    pauseHeadlessQuietly();
                    Runnable ml = pageMenusListener;
                    if (ml != null) ml.run();
                }
            };
            main.postDelayed(delayedPauseTask, 5800L);
        }

        // If PlayerActivity is ALREADY waiting on screen, hand over immediately (zero delay)!
        if (readyCallback != null) {
            ReadyCallback cb = readyCallback;
            readyCallback = null;
            running = false;
            emitStatus(gName + " Ready!", true);
            cb.onStreamReady(res);
            return;
        }

        // Otherwise we are STILL inside the 15-second Ad -> Pre-Buffer ExoPlayer muted for 1 second then PAUSE!
        readyResult = res;
        running = false;
        emitStatus("Buffering " + gName + "...", false);
        prewarmExoPlayer(gen, res);
    }

    /** Smart MIME resolver: NEVER forces APPLICATION_M3U8 on MP4/MKV/WebM direct video streams! */
    static String resolveExoMime(String url, boolean dash, String hint) {
        if (dash || "dash".equalsIgnoreCase(hint)) return MimeTypes.APPLICATION_MPD;
        String p = Sniffer.path(url == null ? "" : url).toLowerCase(Locale.ROOT);
        if (p.endsWith(".mpd")) return MimeTypes.APPLICATION_MPD;
        if (p.endsWith(".flv") || "flv".equalsIgnoreCase(hint)) return MimeTypes.VIDEO_FLV;
        if (p.endsWith(".mp4") || p.endsWith(".m4v") || "mp4".equalsIgnoreCase(hint)) return MimeTypes.VIDEO_MP4;
        if (p.endsWith(".webm")) return MimeTypes.VIDEO_WEBM;
        if (p.endsWith(".mkv")) return MimeTypes.VIDEO_MATROSKA;
        if ("hls".equalsIgnoreCase(hint) || p.endsWith(".m3u8") || p.endsWith(".m3u")) return MimeTypes.APPLICATION_M3U8;
        return "";
    }

    /** Pre-buffers ExoPlayer silently during the 15s Ad: plays ~1 second muted to warm buffer, then pauses ready for 0.1s instant start! */
    private static void prewarmExoPlayer(final int gen, final HotResult res) {
        if (gen != sessionGen || App.app == null) return;
        try {
            ProxySelector.setDefault(new ProxySelector() {
                @Override public List<Proxy> select(URI uri) {
                    return Collections.singletonList(Warp.proxyFor(uri.getHost()));
                }
                @Override public void connectFailed(URI uri, SocketAddress a, IOException e) { }
            });

            Map<String, String> headers = new HashMap<>();
            String ua = AdWebHelper.cleanChromeUa(null);
            try {
                JSONObject h = new JSONObject(res.headersJson);
                for (java.util.Iterator<String> it = h.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (k.equalsIgnoreCase("User-Agent")) ua = h.getString(k); else headers.put(k, h.getString(k));
                }
            } catch (Exception ignored) { }

            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(ua).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12000).setReadTimeoutMs(25000).setDefaultRequestProperties(headers);
            DataSource.Factory web = new ResolvingDataSource.Factory(http, spec -> {
                String cookie = CookieManager.getInstance().getCookie(spec.uri.toString());
                return cookie == null || cookie.isEmpty() ? spec : spec.withAdditionalHeaders(Collections.singletonMap("Cookie", cookie));
            });
            DataSource.Factory data = new DefaultDataSource.Factory(App.app, web);

            String mime = resolveExoMime(res.url, res.dash, res.streamMime);
            MediaItem.Builder item = new MediaItem.Builder().setUri(res.url);
            if (!mime.isEmpty()) item.setMimeType(mime);
            List<MediaItem.SubtitleConfiguration> subs = new ArrayList<>();
            for (int i = 0; i < res.subs.size(); i++) {
                String s = res.subs.get(i);
                subs.add(new MediaItem.SubtitleConfiguration.Builder(Uri.parse(s))
                    .setMimeType(Sniffer.path(s).endsWith(".srt") ? MimeTypes.APPLICATION_SUBRIP : MimeTypes.TEXT_VTT)
                    .setLabel(App.t(R.string.player_subs_file, i + 1, PlayerActivity.fileName(s))).build());
            }
            item.setSubtitleConfigurations(subs);

            final SpeechMeter meter = new SpeechMeter();
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(App.app) {
                @Override protected void buildTextRenderers(Context c, androidx.media3.exoplayer.text.TextOutput out, Looper l, int mode,
                                                            ArrayList<androidx.media3.exoplayer.Renderer> list) {
                    int from = list.size();
                    super.buildTextRenderers(c, out, l, mode, list);
                    for (int i = from; i < list.size(); i++) list.set(i, new androidx.media3.exoplayer.ForwardingRenderer(list.get(i)) {
                        @Override public void render(long pos, long elapsed) throws androidx.media3.exoplayer.ExoPlaybackException { super.render(pos - Subs.delayMs * 1000, elapsed); }
                        @Override public void resetPosition(long pos, boolean joining) throws androidx.media3.exoplayer.ExoPlaybackException { super.resetPosition(pos - Subs.delayMs * 1000, joining); }
                    });
                }
                @Override protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(Context c, boolean floatOut, boolean params) {
                    return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(c).setEnableFloatOutput(floatOut).setEnableAudioTrackPlaybackParams(params)
                        .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[]{meter}).build();
                }
            };

            ExoPlayer exo = new ExoPlayer.Builder(App.app, renderers.setEnableDecoderFallback(true).setMediaCodecSelector(PlayerActivity::decoders))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(data))
                .setHandleAudioBecomingNoisy(true)
                .setLoadControl(fastLoadControl())
                .build();

            exo.setSeekParameters(SeekParameters.CLOSEST_SYNC);
            try {
                android.media.AudioManager am = (android.media.AudioManager) App.app.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) exo.setAudioSessionId(am.generateAudioSessionId());
            } catch (Throwable ignored) { }
            exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setPreferredAudioLanguages(PlayerActivity.audioLanguages())
                .setMaxVideoSize(Integer.MAX_VALUE, PlayerActivity.maxHeight(App.app)).build());
            exo.setVolume(0f);

            long savedPos = History.position(res.siteName, res.pageTitle, res.pageUrl);
            if (PlayerActivity.carryMs > 0 && SystemClock.elapsedRealtime() - PlayerActivity.carryAt < 45000) {
                savedPos = PlayerActivity.carryMs;
                PlayerActivity.carryMs = 0;
            }
            final long startPos = savedPos > 10000 ? savedPos : 0L;

            res.hotPlayer = exo;
            res.hotMediaItem = item;
            res.hotSubList = subs;
            res.hotMeter = meter;
            res.hotResumeMs = startPos;

            exo.addListener(new Player.Listener() {
                boolean warmed;
                @Override public void onPlaybackStateChanged(int s) {
                    if (gen != sessionGen || readyResult != res) return;
                    if (s == Player.STATE_READY && !warmed) {
                        warmed = true;
                        cancelExoStallTimeout();
                        res.playerReady = true;
                        emitStatus("Movie Ready! (" + res.ghostServerName + ")", true);
                        warmPauseTask = () -> {
                            if (gen != sessionGen || readyResult != res || res.hotPlayer == null) return;
                            try {
                                res.hotPlayer.pause();
                                res.hotPlayer.seekTo(startPos);
                            } catch (Throwable ignored) { }
                        };
                        main.postDelayed(warmPauseTask, 900L);
                    }
                }
                @Override public void onPlayerError(PlaybackException e) {
                    if (gen != sessionGen || readyResult != res) return;
                    Log.w(TAG, "Prewarmed stream error -> auto-trying next GhostFlix sub-server!");
                    cancelExoStallTimeout();
                    releaseHotPlayer(res);
                    readyResult = null;
                    running = true;
                    tryNextServer(gen);
                }
            });

            if (startPos > 0) exo.setMediaItem(item.build(), startPos);
            else exo.setMediaItem(item.build());
            exo.prepare();
            exo.play();

            cancelExoStallTimeout();
            exoStallTimeoutTask = () -> {
                if (gen != sessionGen || readyResult != res || res.playerReady) return;
                Log.w(TAG, "Stream stalled > " + EXO_STALL_TIMEOUT_MS + "ms -> auto-trying next GhostFlix sub-server!");
                releaseHotPlayer(res);
                readyResult = null;
                running = true;
                tryNextServer(gen);
            };
            main.postDelayed(exoStallTimeoutTask, EXO_STALL_TIMEOUT_MS);
        } catch (Throwable t) {
            Log.w(TAG, "prewarmExoPlayer skipped: " + t.getMessage());
            emitStatus("Movie Ready! (" + res.ghostServerName + ")", true);
        }
    }

    private static void markAllFailed(int gen) {
        if (gen != sessionGen) return;
        kickGen++;
        destroyHeadless();
        cancelServerTimeout();
        cancelHandoffWait();
        cancelExoStallTimeout();
        cancelDelayedPause();
        running = false;
        failedAll = true;
        emitStatus("Server busy — pick another server", false);
        if (readyCallback != null) {
            ReadyCallback cb = readyCallback;
            readyCallback = null;
            cb.onAllFailed("Change your server");
        }
    }

    private static void emitStatus(String msg, boolean ready) {
        lastStatus = msg;
        StatusListener l = statusListener;
        if (l != null) main.post(() -> l.onStatus(msg, ready));
    }

    private static void cancelHandoffWait() {
        handoffWaiting = false;
        if (handoffTask != null) { main.removeCallbacks(handoffTask); handoffTask = null; }
    }

    private static void cancelExoStallTimeout() {
        if (exoStallTimeoutTask != null) { main.removeCallbacks(exoStallTimeoutTask); exoStallTimeoutTask = null; }
    }

    private static void tryNextSubOrSite(final int gen) {
        if (gen != sessionGen) return;
        String[] nxt = nextUntriedSubServer();
        if (nxt != null && headless != null && sniffer != null) {
            Log.i(TAG, "Auto-switching to GhostFlix sub-server: " + nxt[1]);
            triedSubKeys.add(nxt[0]);
            running = true;
            for (Map.Entry<String, String[]> e : pServers.entrySet()) {
                if (e.getValue() != null) e.getValue()[1] = e.getKey().equals(nxt[0]) ? "1" : "";
            }
            emitStatus("Auto-switching to " + nxt[1] + "...", false);
            cancelDelayedPause();
            mountWebViewToActiveHost(headless);
            headless.onResume();
            headless.resumeTimers();
            sniffer.fresh();
            headless.evaluateJavascript("postMessage({fp:'release'},'*')", null);
            headless.evaluateJavascript("postMessage({fp:'click',k:" + JSONObject.quote(nxt[0])
                + ",kind:'s',label:" + JSONObject.quote(nxt[1]) + "},'*')", null);
            final WebView wv = headless;
            final int myKick = ++kickGen;
            main.postDelayed(() -> {
                if (gen != sessionGen || myKick != kickGen || wv != headless || !running || readyResult != null || (sniffer != null && sniffer.has())) return;
                kickPlay(gen, wv);
            }, 1600L);
            scheduleTimeout(gen, 11000L);
            return;
        }
        running = true;
        tryNextServer(gen);
    }

    private static void cancelDelayedPause() {
        if (delayedPauseTask != null) { main.removeCallbacks(delayedPauseTask); delayedPauseTask = null; }
    }

    private static void cancelServerTimeout() {
        if (serverTimeoutTask != null) { main.removeCallbacks(serverTimeoutTask); serverTimeoutTask = null; }
    }

    private static void destroyHeadless() {
        if (headless == null) return;
        WebView wv = headless;
        headless = null;
        try {
            wv.stopLoading();
            wv.removeJavascriptInterface("AnantPlay");
            wv.setWebChromeClient(null);
            wv.setWebViewClient(new WebViewClient());
            if (wv.getParent() instanceof ViewGroup) {
                ((ViewGroup) wv.getParent()).removeView(wv);
            }
            wv.removeAllViews();
            wv.destroy();
        } catch (Throwable ignored) { }
        headlessCtx = null;
    }

    private static void releaseHotPlayer(HotResult r) {
        if (r == null || r.hotPlayer == null) return;
        try { r.hotPlayer.release(); } catch (Throwable ignored) { }
        r.hotPlayer = null;
    }

    static void cancelAll() {
        main.post(() -> cancelAllInternal(true, true));
    }

    private static void cancelAllInternal(boolean releaseReady, boolean clearListeners) {
        sessionGen++;
        kickGen++;
        cancelServerTimeout();
        cancelHandoffWait();
        cancelExoStallTimeout();
        cancelDelayedPause();
        if (warmPauseTask != null) { main.removeCallbacks(warmPauseTask); warmPauseTask = null; }
        destroyHeadless();
        if (releaseReady && readyResult != null) {
            releaseHotPlayer(readyResult);
            readyResult = null;
        }
        pServers.clear();
        pQualities.clear();
        pAudios.clear();
        pApiUrls.clear();
        deepScanning = false;
        bestCand = null;
        deliveredPriority = 0;
        deliveredForSession = false;
        running = false;
        failedAll = false;
        lastStatus = "";
        if (clearListeners) {
            readyCallback = null;
            statusListener = null;
            pageMenusListener = null;
            masterUpgradeListener = null;
        }
    }

    static final class HeadlessBridge {
        final int gen;
        final Sniffer s;
        HeadlessBridge(int gen, Sniffer s) { this.gen = gen; this.s = s; }

        @JavascriptInterface public void stream(String url, boolean dash, String referer, String origin) {
            if (gen != sessionGen || url == null || url.isEmpty()) return;
            String low = url.toLowerCase(Locale.ROOT);
            if (low.contains("/audio") || low.contains("audio_") || low.contains("tracks-a") || low.contains("only-audio")) return;
            Map<String, String> h = new HashMap<>();
            if (referer != null && !referer.isEmpty()) h.put("Referer", referer);
            if (origin != null && !origin.isEmpty()) h.put("Origin", origin);
            s.manifest(url, dash, h);
            boolean isVariant = low.contains("720p") || low.contains("1080p") || low.contains("480p") || low.contains("360p") || low.contains("tracks-v") || low.contains("chunklist");
            int prio = dash ? 90 : (isVariant ? 25 : 58);
            considerCandidate(gen, new StreamCand(url, dash ? "dash" : "hls", prio, referer, origin, h));
        }

        @JavascriptInterface public void ghostStream(String url, String mime, int priority, String referer, String origin) {
            if (gen != sessionGen || url == null || !url.startsWith("http")) return;
            Map<String, String> h = new HashMap<>();
            if (referer != null && !referer.isEmpty()) h.put("Referer", referer);
            if (origin != null && !origin.isEmpty()) h.put("Origin", origin);
            considerCandidate(gen, new StreamCand(url, mime, priority, referer, origin, h));
        }

        @JavascriptInterface public void ghostBlobM3u8(String text, int priority, String pageUrl, String origin) {
            if (gen != sessionGen || text == null || text.isEmpty()) return;
            App.io.execute(() -> {
                if (gen != sessionGen) return;
                String fileUrl = materializeBlobM3u8(gen, text, pageUrl);
                if (fileUrl != null) {
                    Map<String, String> h = new HashMap<>();
                    if (pageUrl != null && pageUrl.startsWith("http")) h.put("Referer", pageUrl);
                    if (origin != null && origin.startsWith("http")) h.put("Origin", origin);
                    considerCandidate(gen, new StreamCand(fileUrl, "hls", priority, pageUrl, origin, h));
                }
            });
        }

        // Intentionally ignored in GhostFlix extraction mode: assets/frame.js scrapes outer GhostFlix bar + toolbar + subtitles.
        // All clean inner embed servers, multi-dubs, and qualities come exclusively from GHOST_HOOK_JS (hgMenus & hgApiSources)!
        @JavascriptInterface public void servers(String json, int g) { }

        @JavascriptInterface public void searched() { pendingQuery = null; }
        @JavascriptInterface public void picked() {
            pendingPick = null;
            main.post(() -> {
                if (gen != sessionGen || headless == null) return;
                if (pendingEpAfterLoad != null) {
                    int[] ep = pendingEpAfterLoad;
                    pendingEpAfterLoad = null;
                    main.postDelayed(() -> pressEpisode(gen, headless, ep[0], ep[1]), 3000);
                } else {
                    kickPlay(gen, headless);
                }
            });
        }
        @JavascriptInterface public void episodeFound() {
            episodeFound = true;
            main.post(() -> {
                if (gen != sessionGen || !holdForEpisode) return;
                holdForEpisode = false;
                if (sniffer != null) sniffer.switching();
                if (headless != null) kickPlay(gen, headless);
            });
        }
        @JavascriptInterface public void poster(String src) { if (src != null && src.startsWith("http")) curPoster = src; }
        @JavascriptInterface public void scanDone() {
            main.postDelayed(() -> {
                if (gen != sessionGen) return;
                scanDone = true;
                Runnable ml = pageMenusListener;
                if (ml != null) ml.run();
                if (tryPreferredAudio(gen)) return;
                if (handoffWaiting && running && !holdForEpisode) {
                    cancelHandoffWait();
                    onStreamCaptured(gen);
                }
            }, 220L);
        }
        private static final java.util.regex.Pattern JUNK_LBL = java.util.regex.Pattern.compile(
            "(?i)^((quality|server|servers|subtitles?|captions?|audio|provider|source|sources|settings|speed|video|skip|auto)(\\s*[\\u00B7:\\-]\\s*.*)?|"
            + "external\\s*subtitles?|upload\\s*subtitles?|download\\s*app|cinematic.*|theatrical.*|up\\s*to\\s*\\d+p|"
            + "embed|direct|nflix|premium|mega|alpha|vidrift|vidstuck|vidqueen|vidly|cinezo|hindi\\s*2|flix|"
            + "off|on|default|none|\\u2014|--|-)$|"
            + "(?i).*(stream\\s*not\\s*found|not\\s*found|\\bdead\\b|\\boffline\\b|\\bunavailable\\b|\\bfailed\\b|loading\\.{2,}).*"
        );
        private static final java.util.regex.Pattern QUAL_ONLY = java.util.regex.Pattern.compile(
            "(?i)^(auto|hd|sd|uhd|fhd|4k|8k|\\d{3,4}p(\\s*\\d*fps)?)$"
        );
        private static final java.util.regex.Pattern WORLD_SUB_ONLY = java.util.regex.Pattern.compile(
            "(?i)^(arabic|bengali|bulgarian|chinese|croatian|czech|danish|dutch|estonian|finnish|french|german|greek|hebrew|hungarian|indonesian|italian|japanese|korean|latvian|lithuanian|malay|norwegian|persian|polish|portuguese(\\s*\\([^)]*\\))?|romanian|russian|serbian|slovak|slovenian|spanish(\\s*\\([^)]*\\))?|swedish|thai|turkish|ukrainian|vietnamese)$"
        );

        private void putDedup(Map<String, String[]> target, String kind, String key, String label, boolean on) {
            if (label == null) return;
            String clean = label.trim();
            if (clean.length() < 2 || clean.length() > 52) return;
            if (JUNK_LBL.matcher(clean).matches()) return;
            if ("q".equals(kind) && !QUAL_ONLY.matcher(clean).matches()) return;
            if ("a".equals(kind) && WORLD_SUB_ONLY.matcher(clean).matches()) return;
            if ("s".equals(kind) && WORLD_SUB_ONLY.matcher(clean).matches()) return;
            String low = clean.toLowerCase(Locale.ROOT);
            String existingKey = null;
            for (Map.Entry<String, String[]> e : target.entrySet()) {
                if (e.getValue() != null && e.getValue()[0].trim().toLowerCase(Locale.ROOT).equals(low)) {
                    existingKey = e.getKey();
                    break;
                }
            }
            if (existingKey != null) {
                if (existingKey.startsWith("api:") && !key.startsWith("api:")) {
                    if (on) target.get(existingKey)[1] = "1";
                    return;
                }
                if (key.startsWith("hg:") || key.startsWith("api:")) {
                    boolean wasOn = !target.get(existingKey)[1].isEmpty();
                    if (!existingKey.equals(key)) target.remove(existingKey);
                    target.put(key, new String[]{clean, (on || wasOn) ? "1" : ""});
                } else if (on) {
                    target.get(existingKey)[1] = "1";
                }
                return;
            }
            target.put(key, new String[]{clean, on ? "1" : ""});
        }

        @JavascriptInterface public void hgMenus(String json, int g, String frameId) {
            if (gen != sessionGen || json == null || json.isEmpty()) return;
            try {
                JSONArray a = new JSONArray(json);
                main.post(() -> {
                    if (gen != sessionGen) return;
                    try {
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject o = a.getJSONObject(i);
                            String k = o.optString("k");
                            String lbl = o.optString("label").trim();
                            String kind = o.optString("kind");
                            boolean on = o.optBoolean("on");
                            if (k.isEmpty() || lbl.isEmpty()) continue;
                            if ("q".equals(kind)) putDedup(pQualities, "q", k, lbl, on);
                            else if ("a".equals(kind)) putDedup(pAudios, "a", k, lbl, on);
                            else putDedup(pServers, "s", k, lbl, on);
                        }
                        Runnable ml = pageMenusListener;
                        if (ml != null) ml.run();
                    } catch (Throwable ignored) { }
                });
            } catch (Throwable ignored) { }
        }

        @JavascriptInterface public void hgApiSources(String json, String pageUrl, String origin) {
            if (gen != sessionGen || json == null || json.isEmpty()) return;
            try {
                JSONArray a = new JSONArray(json);
                main.post(() -> {
                    if (gen != sessionGen) return;
                    try {
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject o = a.getJSONObject(i);
                            String u = o.optString("u").trim();
                            String m = o.optString("m").trim();
                            String lbl = o.optString("label").trim();
                            String kind = o.optString("kind").trim();
                            if (!u.startsWith("http") || lbl.isEmpty()) continue;
                            String ak = "api:" + (++apiSeq);
                            Map<String, String> h = new HashMap<>();
                            if (pageUrl != null && pageUrl.startsWith("http")) h.put("Referer", pageUrl);
                            if (origin != null && origin.startsWith("http")) h.put("Origin", origin);
                            pApiUrls.put(ak, new StreamCand(u, m, 95, pageUrl, origin, h));
                            if ("q".equals(kind)) putDedup(pQualities, "q", ak, lbl, false);
                            else if ("a".equals(kind)) {
                                putDedup(pAudios, "a", ak, lbl, false);
                                putDedup(pServers, "s", ak, lbl, false);
                            } else {
                                putDedup(pServers, "s", ak, lbl, false);
                            }
                        }
                        Runnable ml = pageMenusListener;
                        if (ml != null) ml.run();
                    } catch (Throwable ignored) { }
                });
            } catch (Throwable ignored) { }
        }

        @JavascriptInterface public void hgScanDone(int g) {
            if (gen != sessionGen) return;
            main.post(() -> {
                if (gen != sessionGen) return;
                Runnable ml = pageMenusListener;
                if (ml != null) ml.run();
            });
        }

        @JavascriptInterface public void openNative() { }
        @JavascriptInterface public void videoPlaying() { }
        @JavascriptInterface public boolean cleanVideo() { return true; }
        @JavascriptInterface public boolean pointer() { return false; }
        @JavascriptInterface public void clicked(String href) { }
    }
}
