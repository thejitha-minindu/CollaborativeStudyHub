package com.studyhub.common;

import java.net.*;
import java.util.*;

/** Active physical IPv4 interfaces, refreshed so Wi-Fi changes do not require a restart. */
public final class LanAddresses {
    private LanAddresses() {}
    public record Adapter(Inet4Address address, InetAddress broadcast, String name) {}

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
                        Adapter adapter = new Adapter(ip, entry.getBroadcast(), nic.getDisplayName());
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

    public static String preferredAddress() {
        List<Adapter> interfaces = active();
        return interfaces.isEmpty() ? NetworkConfig.LOCALHOST_IP : interfaces.get(0).address().getHostAddress();
    }
}
