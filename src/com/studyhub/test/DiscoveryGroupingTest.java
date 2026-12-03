package com.studyhub.test;

import com.studyhub.common.LanAddresses;
import com.studyhub.udp.LanDiscoveryListener;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Offline check (no sockets) that one multi-homed host shows up as ONE workspace card.
 * Reproduces a laptop with two Wi-Fi adapters plus a WireGuard VPN as the default route, where
 * the same server used to appear three times with three different IPs.
 */
public final class DiscoveryGroupingTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        LanDiscoveryListener listener = new LanDiscoveryListener(null, null); // never started: no ports used
        Method parse = LanDiscoveryListener.class.getDeclaredMethod("parseBeacon", String.class, String.class);
        parse.setAccessible(true);

        String local = LanAddresses.preferredAddress();
        String vpn = "10.0.236.10";
        String secondWifi = "198.51.100.7"; // documentation range: never one of our own subnets
        String beacon = "BEACON|1|CS Networking Study Group|9443|9000|9005|9877|0|" + local + "|0123456789abcdef";

        parse.invoke(listener, beacon, vpn);
        parse.invoke(listener, beacon, secondWifi);
        parse.invoke(listener, beacon, local);
        List<LanDiscoveryListener.DiscoveredHub> hubs = listener.getDiscoveredHubs();
        check(hubs.size() == 1, "One host heard via three addresses is a single workspace card (got " + hubs.size() + ")");
        check(hubs.get(0).hostAddress.equals(local),
            "A local host is joined through this machine's preferred address " + local + " (got " + hubs.get(0).hostAddress + ")");

        parse.invoke(listener, "BEACON|2|CS Networking Study Group|9443|9000|9005|9877|0|" + local + "|fedcba9876543210", "198.51.100.9");
        check(listener.getDiscoveredHubs().size() == 2, "Two different hosts with the same workspace name stay separate cards");

        // Remote host heard both via a VPN route and on our own Wi-Fi subnet: pick the Wi-Fi one.
        List<LanAddresses.Adapter> adapters = LanAddresses.active();
        if (!adapters.isEmpty() && adapters.get(0).prefixLength() >= 8 && adapters.get(0).prefixLength() <= 30) {
            byte[] b = adapters.get(0).address().getAddress();
            String neighbour = (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + "." + (((b[3] & 0xFF) == 250) ? 251 : 250);
            String remoteBeacon = "BEACON|3|Remote group|9443|9000|9005|9877|1|" + neighbour + "|00112233445566aa";
            parse.invoke(listener, remoteBeacon, vpn);
            parse.invoke(listener, remoteBeacon, neighbour);
            String chosen = listener.getDiscoveredHubs().stream()
                .filter(h -> h.hubName.equals("Remote group")).findFirst().orElseThrow().hostAddress;
            check(chosen.equals(neighbour), "A remote host is joined via our Wi-Fi subnet, not the VPN route (got " + chosen + ")");
        } else {
            System.out.println("  - Skipped remote-subnet check: no active LAN adapter");
        }

        // Hosts without an ID (older builds) keep the old per-address behaviour.
        String legacy = "BEACON|4|Old host|9443|9000|9005|9877|0|192.0.2.5";
        parse.invoke(listener, legacy, "192.0.2.5");
        parse.invoke(listener, legacy, "192.0.2.6");
        long legacyCards = listener.getDiscoveredHubs().stream().filter(h -> h.hubName.equals("Old host")).count();
        check(legacyCards == 2, "Beacons from older hosts without an ID are still listed");

        System.out.println("Discovery grouping checks passed: " + passed);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            System.err.println("FAILED: " + message);
            System.exit(1);
        }
        passed++;
        System.out.println("  ✓ " + message);
    }
}
