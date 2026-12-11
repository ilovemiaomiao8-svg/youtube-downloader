package com.ytdl.bt;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.Locale;

/**
 * Detects physical LAN/WLAN IPv4 interfaces so BitTorrent P2P traffic can automatically bypass
 * VPN/TUN virtual adapters (e.g. Clash/Mihomo {@code tun0} / {@code 172.19.0.1}) whose upstream
 * proxy nodes typically block or throttle BitTorrent peer connections.
 */
public final class BtNetworkHelper {

    private static final String[] VIRTUAL_ADAPTER_KEYWORDS = {
            "tun", "tap", "utun", "wintun", "wireguard", "wg",
            "clash", "mihomo", "sing-box", "meta", "nekobox", "v2ray",
            "vethernet", "hyper-v", "wsl", "docker", "vmware", "virtualbox", "vbox",
            "zerotier", "tailscale", "hamachi", "radmin", "teredo", "isatap", "loopback",
            "bluetooth", "npcap", "virtual"
    };

    private static final String[] PHYSICAL_PREFERRED_KEYWORDS = {
            "wlan", "wi-fi", "wifi", "wireless", "ethernet", "以太网", "本地连接", "en0", "eth0", "enp", "wlp"
    };

    private BtNetworkHelper() {
    }

    /**
     * When a TUN/VPN virtual adapter is active on the host, returns the best physical LAN/WLAN
     * IPv4 address (e.g. {@code 192.168.31.245}) to bind libtorrent's listen & outgoing interfaces to.
     * Returns {@code null} when no TUN/VPN adapter is detected or no suitable physical IPv4 exists.
     */
    public static String detectPhysicalIpv4IfTunActive() {
        boolean tunPresent = false;
        String bestPreferredIp = null;
        String bestFallbackIp = null;

        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) {
                return null;
            }
            while (ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                String name = safeLower(nif.getName());
                String display = safeLower(nif.getDisplayName());

                boolean isVirtual = nif.isVirtual() || nif.isPointToPoint()
                        || containsAny(name, VIRTUAL_ADAPTER_KEYWORDS)
                        || containsAny(display, VIRTUAL_ADAPTER_KEYWORDS);

                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address)) {
                        continue;
                    }
                    String ip = addr.getHostAddress();
                    if (isTunAddress(ip)) {
                        tunPresent = true;
                        continue;
                    }
                    if (isVirtual) {
                        if (isLikelyTunAdapter(name, display)) {
                            tunPresent = true;
                        }
                        continue;
                    }
                    if (addr.isLinkLocalAddress() || addr.isLoopbackAddress() || ip.startsWith("169.254.") || ip.startsWith("198.18.")) {
                        continue;
                    }
                    boolean preferred = containsAny(name, PHYSICAL_PREFERRED_KEYWORDS)
                            || containsAny(display, PHYSICAL_PREFERRED_KEYWORDS)
                            || ip.startsWith("192.168.");
                    if (preferred && bestPreferredIp == null) {
                        bestPreferredIp = ip;
                    } else if (bestFallbackIp == null) {
                        bestFallbackIp = ip;
                    }
                }
            }
        } catch (Exception ignored) {
            return null;
        }

        if (!tunPresent) {
            return null;
        }
        return bestPreferredIp != null ? bestPreferredIp : bestFallbackIp;
    }

    static boolean isTunAddress(String ipv4) {
        if (ipv4 == null) {
            return false;
        }
        // Clash/Mihomo default TUN subnet (198.18.0.0/15 Fake-IP or 172.19.0.1 / 172.18.0.1)
        return ipv4.startsWith("198.18.") || ipv4.startsWith("198.19.")
                || "172.19.0.1".equals(ipv4) || "172.18.0.1".equals(ipv4);
    }

    static boolean isLikelyTunAdapter(String nameLower, String displayLower) {
        String[] tunHints = {"tun", "wintun", "utun", "clash", "mihomo", "sing-box", "wireguard", "wg"};
        return containsAny(nameLower, tunHints) || containsAny(displayLower, tunHints);
    }

    private static boolean containsAny(String text, String[] keywords) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static String safeLower(String s) {
        return s != null ? s.toLowerCase(Locale.ROOT) : "";
    }
}
