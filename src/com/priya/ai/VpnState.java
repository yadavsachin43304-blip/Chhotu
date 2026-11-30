package com.priya.ai;

import java.util.List;
import java.util.Locale;

/**
 * v37-video: is a VPN on, and what to do when it is not (pure logic; VideoPipeline feeds it the real
 * ConnectivityManager / NetworkInterface readings through {@link Probe}). CapCut is blocked in India, so the
 * pipeline opens CapCut only with a VPN on.
 */
final class VpnState {

    private VpnState() {}

    /** What the phone reports. Android: getAllNetworks() + NetworkCapabilities.hasTransport(TRANSPORT_VPN), NetworkInterface. */
    interface Probe {
        /** One entry per network: true when that network has TRANSPORT_VPN. Empty when the capability API gave nothing. */
        List<Boolean> networksVpn();
        /** Names of network interfaces that are up (tun0, wlan0, …); may be empty. */
        List<String> upInterfaces();
    }

    /** TRANSPORT_VPN on any network wins; else an up tun/ppp/wg/ipsec/tap interface counts as a VPN. */
    static boolean isOn(Probe p) {
        if (p == null) return false;
        List<Boolean> n = p.networksVpn();
        if (n != null) for (Boolean b : n) if (Boolean.TRUE.equals(b)) return true;
        List<String> ifs = p.upInterfaces();
        if (ifs != null) {
            for (String i : ifs) {
                String l = i == null ? "" : i.toLowerCase(Locale.ROOT);
                if (l.startsWith("tun") || l.startsWith("ppp") || l.startsWith("wg") || l.startsWith("ipsec") || l.startsWith("tap")
                        || l.startsWith("utun")) return true;
            }
        }
        return false;
    }

    enum Action { PROCEED, OPEN_VPN_APP, ASK_OWNER }

    /** VPN on → go; VPN app installed and Sachin allowed Maya to open it → open it; else ask him to switch it on. */
    static Action decide(boolean vpnOn, String vpnPkg, boolean ownerAllowedOpen) {
        if (vpnOn) return Action.PROCEED;
        if (vpnPkg != null && !vpnPkg.isEmpty() && ownerAllowedOpen) return Action.OPEN_VPN_APP;
        return Action.ASK_OWNER;
    }

    /** Well-known VPN apps (package names). */
    static final String[] KNOWN = {
            "ch.protonvpn.android", "com.cloudflare.onedotonedotone", "free.vpn.unblock.proxy.turbovpn", "com.windscribe.vpn",
            "hotspotshield.android.vpn", "com.nordvpn.android", "com.expressvpn.vpn", "com.surfshark.vpnclient.android",
            "com.psiphon3", "com.psiphon3.subscription", "com.fast.free.unblock.thunder.vpn", "com.free.vpn.super.hotspot.open",
            "com.tunnelbear.android", "hideme.android.vpn", "com.urbanvpn.android", "com.xvpn.android", "com.vpn.free.hotspot.secure.vpnify",
            "com.privateinternetaccess.android", "com.kaspersky.secure.connection", "com.avast.android.vpn", "org.torproject.android",
            "com.google.android.apps.subscriptions.red"
    };

    /**
     * The VPN app to open. apps = installed launcher apps as {label, package}. The remembered one wins, then a known
     * package, then any app whose label says VPN. null = none.
     */
    static String pickVpnApp(List<String[]> apps, String remembered) {
        if (apps == null) return null;
        if (remembered != null && !remembered.isEmpty()) for (String[] a : apps) if (remembered.equals(a[1])) return a[1];
        for (String k : KNOWN) for (String[] a : apps) if (k.equals(a[1])) return a[1];
        for (String[] a : apps) {
            String l = a[0] == null ? "" : a[0].toLowerCase(Locale.ROOT);
            String p = a[1] == null ? "" : a[1].toLowerCase(Locale.ROOT);
            if (p.equals("com.priya.ai")) continue;
            if (l.matches(".*\\bvpn\\b.*") || l.equals("1.1.1.1") || p.contains(".vpn") || p.contains("vpn.")) return a[1];
        }
        return null;
    }
}
