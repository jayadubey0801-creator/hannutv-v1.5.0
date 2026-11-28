package me.champdev.weblock;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;

import java.net.InetAddress;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Fast Private DNS / AdBlocker detector on its own thread pool (never blocked by App.io). */
final class DnsGuard {
    private static final ExecutorService pool = Executors.newCachedThreadPool();

    private static final String[] ADBLOCK_DNS_KEYWORDS = {
        "adguard", "nextdns", "controld", "mullvad", "rethink", "quad9", "pihole",
        "pi-hole", "dns0", "blokada", "adblock", "cleanbrowsing", "ahadns",
        "libredns", "dnsforge", "tiarap", "adfree", "block"
    };

    private static final String[] AD_HOSTS = {
        "bancadeltempoidea.org",
        "www.highperformanceformat.com",
        "pagead2.googlesyndication.com",
        "googleads.g.doubleclick.net"
    };

    /** Instant (<1 ms) check for known adblock Private DNS hostnames. Safe on main thread. */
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

    /** Fast parallel DNS probe with hard 2.2s cap. */
    static boolean isBlockedNow(Context ctx) {
        if (hasKnownPrivateDns(ctx)) return true;

        AtomicBoolean internetOk = new AtomicBoolean(false);
        AtomicInteger blockedCount = new AtomicInteger(0);
        CountDownLatch latch = new CountDownLatch(1 + AD_HOSTS.length);

        pool.execute(() -> {
            try {
                InetAddress[] a = InetAddress.getAllByName("google.com");
                if (a != null && a.length > 0) internetOk.set(true);
            } catch (Exception ignored) { }
            finally { latch.countDown(); }
        });

        for (String host : AD_HOSTS) {
            pool.execute(() -> {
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
                    if (sinkholed) blockedCount.incrementAndGet();
                } catch (Exception e) {
                    blockedCount.incrementAndGet();
                } finally {
                    latch.countDown();
                }
            });
        }

        try { latch.await(2200, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) { }
        if (!internetOk.get()) return false;   // offline, not adblock DNS
        if (hasAnyCustomPrivateDns(ctx) && blockedCount.get() >= 1) return true;
        return blockedCount.get() >= 2;
    }

    static void check(Context ctx, Consumer<Boolean> onResult) {
        if (hasKnownPrivateDns(ctx)) {
            App.main.post(() -> onResult.accept(true));
            return;
        }
        Context appCtx = ctx.getApplicationContext();
        pool.execute(() -> {
            boolean blocked = isBlockedNow(appCtx);
            App.main.post(() -> onResult.accept(blocked));
        });
    }
}
