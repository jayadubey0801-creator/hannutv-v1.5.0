package me.champdev.weblock;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;

import java.net.InetAddress;
import java.util.Locale;
import java.util.function.Consumer;

/** Detects Private DNS / Ad-blocking DNS so streaming servers and ads cannot be bypassed with adblock DNS. */
final class DnsGuard {
    private static final String[] ADBLOCK_DNS_KEYWORDS = {
        "adguard", "nextdns", "controld", "mullvad", "rethink", "quad9", "pihole",
        "pi-hole", "dns0", "blokada", "adblock", "cleanbrowsing", "ahadns",
        "libredns", "dnsforge", "tiarap", "adfree", "block"
    };

    private static final String[] NORMAL_HOSTS = {
        "google.com", "cloudflare.com"
    };

    private static final String[] AD_HOSTS = {
        "www.highperformanceformat.com",
        "unityads.unity3d.com",
        "pagead2.googlesyndication.com",
        "googleads.g.doubleclick.net"
    };

    static boolean hasKnownPrivateDns(Context ctx) {
        if (Build.VERSION.SDK_INT < 28 || ctx == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            LinkProperties lp = cm.getLinkProperties(net);
            if (lp == null || !lp.isPrivateDnsActive()) return false;
            String server = lp.getPrivateDnsServerName();
            if (server == null || server.trim().isEmpty()) return false;
            String s = server.toLowerCase(Locale.ROOT);
            for (String kw : ADBLOCK_DNS_KEYWORDS) {
                if (s.contains(kw)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    static boolean hasAnyCustomPrivateDns(Context ctx) {
        if (Build.VERSION.SDK_INT < 28 || ctx == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            LinkProperties lp = cm.getLinkProperties(net);
            if (lp == null || !lp.isPrivateDnsActive()) return false;
            String server = lp.getPrivateDnsServerName();
            return server != null && !server.trim().isEmpty();
        } catch (Throwable ignored) { }
        return false;
    }

    /** Blocking check — call off the main thread. */
    static boolean isBlockedNow(Context ctx) {
        if (hasKnownPrivateDns(ctx)) return true;
        boolean internetOk = false;
        for (String h : NORMAL_HOSTS) {
            try {
                InetAddress[] addrs = InetAddress.getAllByName(h);
                if (addrs != null && addrs.length > 0) { internetOk = true; break; }
            } catch (Exception ignored) { }
        }
        if (!internetOk) return false;   // user is offline, not using an adblock DNS

        int blockedCount = 0;
        for (String host : AD_HOSTS) {
            try {
                InetAddress[] addrs = InetAddress.getAllByName(host);
                boolean sinkholed = (addrs == null || addrs.length == 0);
                if (!sinkholed) {
                    for (InetAddress a : addrs) {
                        String ip = a.getHostAddress();
                        if (a.isLoopbackAddress() || "0.0.0.0".equals(ip) || "::".equals(ip) || "::1".equals(ip)) {
                            sinkholed = true;
                            break;
                        }
                    }
                }
                if (sinkholed) blockedCount++;
            } catch (Exception e) {
                blockedCount++;   // NXDOMAIN while normal internet works -> DNS blocker
            }
        }
        if (hasAnyCustomPrivateDns(ctx) && blockedCount >= 1) return true;
        return blockedCount >= 2;
    }

    /** Runs DNS check on background thread and delivers result on the main thread. */
    static void check(Context ctx, Consumer<Boolean> onResult) {
        Context appCtx = ctx.getApplicationContext();
        App.io.execute(() -> {
            boolean blocked = isBlockedNow(appCtx);
            App.main.post(() -> onResult.accept(blocked));
        });
    }
}
