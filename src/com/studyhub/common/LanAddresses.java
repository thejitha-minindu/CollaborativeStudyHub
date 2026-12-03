package com.studyhub.common;

import java.net.*;
import java.util.*;

/** Active physical IPv4 interfaces, refreshed so Wi-Fi changes do not require a restart. */
public final class LanAddresses {
    private LanAddresses() {}
    public record Adapter(Inet4Address address, InetAddress broadcast, String name, int prefixLength) {
        /** True when {@code ip} is on this adapter's IPv4 subnet. */
        public boolean contains(String ip) {
            try {
                InetAddress other = InetAddress.getByName(ip);
                if (!(other instanceof Inet4Address) || prefixLength <= 0 || prefixLength > 32) return false;
                int mask = prefixLength == 32 ? -1 : ~((1 << (32 - prefixLength)) - 1);
                return (toInt(address) & mask) == (toInt((Inet4Address) other) & mask);
            } catch (Exception e) {
                return false;
            }
        }
    }

    private static final List<String> VIRTUAL_ADAPTER_TOKENS = List.of(
        "vethernet", "hyper-v", "wsl", "virtualbox", "vbox",
        "vmware", "vmnet", "docker", "podman", "veth",
        "npcap", "loopback", "tap-", "tun", "tailscale", "zerotier", "wireguard"
    );

    public static List<Adapter> active() {
        List<Adapter> physical = new ArrayList<>();
        List<Adapter> virtualFallback = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return List.of();
            for (NetworkInterface nic : Collections.list(interfaces)) {
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual()) continue;
                boolean virtualSwitch = isVirtualSwitch(nic);
                for (InterfaceAddress entry : nic.getInterfaceAddresses()) {
                    if (entry.getAddress() instanceof Inet4Address ip && !ip.isLoopbackAddress()
                            && !ip.isLinkLocalAddress()) {
                        Adapter adapter = new Adapter(ip, entry.getBroadcast(), nic.getDisplayName(), entry.getNetworkPrefixLength());
                        if (virtualSwitch) {
                            virtualFallback.add(adapter);
                        } else {
                            physical.add(adapter);
                        }
                    }
                }
            }
        } catch (SocketException ignored) { /* Manual connection remains available. */ }
        List<Adapter> result = physical.isEmpty() ? virtualFallback : physical;
        result.sort(Comparator.comparingInt(LanAddresses::rank).thenComparing(a -> a.address().getHostAddress()));
        return List.copyOf(result);
    }

    private static boolean isVirtualSwitch(NetworkInterface nic) {
        String combined = (nic.getName() + " " + nic.getDisplayName()).toLowerCase(Locale.ROOT);
        for (String token : VIRTUAL_ADAPTER_TOKENS) {
            if (combined.contains(token)) return true;
        }
        return false;
    }

    private static int rank(Adapter a) {
        String name = a.name().toLowerCase(Locale.ROOT);
        boolean wifi = name.contains("wi-fi") || name.contains("wifi") || name.contains("wireless") || name.contains("wlan");
        return (a.address().isSiteLocalAddress() ? 0 : 4) + (wifi ? 0 : 1);
    }

    /** True when {@code ip} shares a subnet with one of this machine's active LAN adapters. */
    public static boolean onLocalSubnet(String ip) {
        for (Adapter adapter : active()) if (adapter.contains(ip)) return true;
        return false;
    }

    private static int toInt(Inet4Address ip) {
        byte[] b = ip.getAddress();
        return ((b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16) | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
    }

    public static String preferredAddress() {
        List<Adapter> interfaces = active();
        return interfaces.isEmpty() ? NetworkConfig.LOCALHOST_IP : interfaces.get(0).address().getHostAddress();
    }
}
