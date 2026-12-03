package com.studyhub.udp;

import com.studyhub.common.NetworkConfig;
import com.studyhub.common.PacketLogEvent;
import com.studyhub.common.ProtocolConstants;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * [MEMBER 4: UDP Connectionless Networking]
 * UDP listener capturing LAN discovery beacons on Port 9876.
 * Implements non-blocking polling using SocketTimeoutException handling.
 */
public class LanDiscoveryListener {

    public static class DiscoveredHub {
        public final String hubName;
        public final String hostAddress;
        public final int tlsPort;
        public final int nioPort;
        public final int filePort;
        public final int pulsePort;
        public final int activeUsers;
        public final long lastSeenTimestamp;

        public DiscoveredHub(String hubName, String hostAddress, int tlsPort, int nioPort, int filePort, int pulsePort, int activeUsers) {
            this.hubName = hubName;
            this.hostAddress = hostAddress;
            this.tlsPort = tlsPort;
            this.nioPort = nioPort;
            this.filePort = filePort;
            this.pulsePort = pulsePort;
            this.activeUsers = activeUsers;
            this.lastSeenTimestamp = System.currentTimeMillis();
        }

        @Override
        public String toString() {
            return String.format("%s (%s) [TLS:%d, Users:%d]", hubName, hostAddress, tlsPort, activeUsers);
        }
    }

    private final Consumer<PacketLogEvent> telemetrySink;
    private final Consumer<List<DiscoveredHub>> discoveryCallback;

    private DatagramSocket socket;
    private Thread listenerThread;
    private volatile boolean running = false;

    public LanDiscoveryListener(Consumer<PacketLogEvent> telemetrySink, Consumer<List<DiscoveredHub>> discoveryCallback) {
        this.telemetrySink = telemetrySink != null ? telemetrySink : e -> {};
        this.discoveryCallback = discoveryCallback != null ? discoveryCallback : h -> {};
    }

    public void start() {
        try {
            socket = new DatagramSocket(null);
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(NetworkConfig.UDP_DISCOVERY_PORT));
            socket.setSoTimeout(NetworkConfig.UDP_DISCOVERY_TIMEOUT_MS);
            running = true;

            listenerThread = new Thread(this::listenLoop, "UDP-Discovery-Listener");
            listenerThread.setDaemon(true);
            listenerThread.start();

            telemetrySink.accept(new PacketLogEvent(
                PacketLogEvent.Module.UDP_BEACON,
                PacketLogEvent.Direction.INTERNAL,
                "Discovery Listener Active",
                "Listening on UDP Port " + NetworkConfig.UDP_DISCOVERY_PORT + " (Timeout: " + NetworkConfig.UDP_DISCOVERY_TIMEOUT_MS + "ms)"
            ));

        } catch (Exception e) {
            if (socket != null) socket.close();
            telemetrySink.accept(new PacketLogEvent(
                PacketLogEvent.Module.UDP_BEACON,
                PacketLogEvent.Direction.INTERNAL,
                "Discovery Bind Note",
                "Port 9876 in use or restricted: " + e.getMessage() + ". Manual IP input available."
            ));
        }
    }

    private void listenLoop() {
        byte[] buffer = new byte[2048];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

        while (running && socket != null && !socket.isClosed()) {
            try {
                packet.setLength(buffer.length);
                socket.receive(packet);
                purgeStaleHubs();
                String raw = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
                String senderIp = packet.getAddress().getHostAddress();

                telemetrySink.accept(new PacketLogEvent(
                    PacketLogEvent.Module.UDP_BEACON,
                    PacketLogEvent.Direction.RX,
                    "UDP Beacon Received",
                    "From: " + senderIp + ":" + packet.getPort() + " | Payload: " + raw
                ));

                parseBeacon(raw, senderIp);

            } catch (SocketTimeoutException e) {
                // Graceful timeout: clean stale hubs and log inspection heartbeat
                telemetrySink.accept(new PacketLogEvent(
                    PacketLogEvent.Module.UDP_BEACON,
                    PacketLogEvent.Direction.INTERNAL,
                    "SocketTimeoutException Handled",
                    "No datagram received within 4000ms timeout window - continuing listen loop cleanly."
                ));
                purgeStaleHubs();
            } catch (Exception e) {
                if (running) {
                    telemetrySink.accept(new PacketLogEvent(
                        PacketLogEvent.Module.UDP_BEACON,
                        PacketLogEvent.Direction.INTERNAL,
                        "Discovery Listener Exception",
                        e.getMessage()
                    ));
                }
            }
        }
    }

    /** One server process, possibly heard through several of its network adapters. */
    private static final class HostEntry {
        String hubName;
        int tlsPort, nioPort, filePort, pulsePort, activeUsers;
        final Map<String, Long> addresses = new LinkedHashMap<>(); // source IPv4 -> last heard
        String chosen;
    }

    private static final long STALE_MS = 12000;
    private final Map<String, HostEntry> hosts = new LinkedHashMap<>(); // guarded by itself

    private void parseBeacon(String raw, String senderIp) {
        String[] parts = raw.split(ProtocolConstants.DELIMITER_REGEX);
        // Format: BEACON|<seq>|<hubName>|<tls>|<nio>|<file>|<pulse>|<activeUsers>[|<advertisedIp>[|<hostId>]]
        if (parts.length >= 8 && ProtocolConstants.UDP_BEACON_HEADER.equals(parts[0])) {
            try {
                String hubName = parts[2];
                int tlsPort = Integer.parseInt(parts[3]);
                int nioPort = Integer.parseInt(parts[4]);
                int filePort = Integer.parseInt(parts[5]);
                int pulsePort = Integer.parseInt(parts[6]);
                int activeUsers = Integer.parseInt(parts[7]);

                if (hubName.isBlank() || hubName.length() > 80 || activeUsers < 0
                    || tlsPort != NetworkConfig.TLS_AUTH_PORT || nioPort != NetworkConfig.NIO_CHAT_PORT
                    || filePort != NetworkConfig.FILE_TRANSFER_PORT || pulsePort != NetworkConfig.UDP_PULSE_PORT) return;
                // Trust the actual packet source. A local loopback beacon carries the host's LAN address.
                if ((senderIp.startsWith("127.") || senderIp.equals("0.0.0.0")) && parts.length >= 9
                    && parts[8].matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) {
                    senderIp = parts[8];
                }
                // Group by the host's ID when it sends one, so a server reached through two Wi-Fi
                // adapters and a VPN is ONE workspace card. Older hosts fall back to IP + name.
                boolean hasHostId = parts.length >= 10 && parts[9].matches("[0-9a-f]{8,32}");
                String key = hasHostId ? "id:" + parts[9] : senderIp + ":" + hubName;

                synchronized (hosts) {
                    HostEntry entry = hosts.computeIfAbsent(key, k -> new HostEntry());
                    entry.hubName = hubName;
                    entry.tlsPort = tlsPort; entry.nioPort = nioPort; entry.filePort = filePort; entry.pulsePort = pulsePort;
                    entry.activeUsers = activeUsers;
                    entry.addresses.put(senderIp, System.currentTimeMillis());
                    entry.chosen = bestAddress(entry);
                }
                discoveryCallback.accept(getDiscoveredHubs());

            } catch (NumberFormatException ignored) {}
        }
    }

    /**
     * Which of a host's addresses to connect to: this machine's own preferred address when the
     * host is local; otherwise one on the same subnet as us (reachable over the Wi-Fi), then any
     * private address, then the rest (e.g. a VPN default route). Keeps the current choice on ties
     * so the card does not flip between equally good addresses.
     */
    private String bestAddress(HostEntry entry) {
        String preferredLocal = cachedPreferredAddress();
        String best = null;
        int bestScore = Integer.MAX_VALUE;
        for (String ip : entry.addresses.keySet()) {
            int score = addressScore(ip, preferredLocal);
            boolean better = score < bestScore
                || (score == bestScore && ip.equals(entry.chosen))
                || (score == bestScore && best != null && !best.equals(entry.chosen) && ip.compareTo(best) < 0);
            if (better) { best = ip; bestScore = score; }
        }
        return best;
    }

    private int addressScore(String ip, String preferredLocal) {
        if (ip.equals(preferredLocal)) return 0;
        if (cachedOnLocalSubnet(ip)) return 1;
        try {
            if (java.net.InetAddress.getByName(ip).isSiteLocalAddress()) return 2;
        } catch (Exception ignored) { /* fall through */ }
        return 3;
    }

    // Adapter enumeration is comparatively slow; beacons arrive several times a second.
    private volatile List<com.studyhub.common.LanAddresses.Adapter> adapterCache = List.of();
    private volatile String preferredCache = "";
    private volatile long adapterCacheTime;

    private void refreshAdapterCache() {
        long now = System.currentTimeMillis();
        if (now - adapterCacheTime < 5000) return;
        adapterCache = com.studyhub.common.LanAddresses.active();
        preferredCache = adapterCache.isEmpty() ? "" : adapterCache.get(0).address().getHostAddress();
        adapterCacheTime = now;
    }

    private String cachedPreferredAddress() { refreshAdapterCache(); return preferredCache; }

    private boolean cachedOnLocalSubnet(String ip) {
        refreshAdapterCache();
        for (com.studyhub.common.LanAddresses.Adapter adapter : adapterCache) if (adapter.contains(ip)) return true;
        return false;
    }

    private void purgeStaleHubs() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        synchronized (hosts) {
            for (java.util.Iterator<HostEntry> it = hosts.values().iterator(); it.hasNext(); ) {
                HostEntry entry = it.next();
                if (entry.addresses.values().removeIf(seen -> now - seen > STALE_MS)) {
                    changed = true;
                    if (entry.addresses.isEmpty()) it.remove();
                    else entry.chosen = bestAddress(entry);
                }
            }
        }
        if (changed) {
            discoveryCallback.accept(getDiscoveredHubs());
        }
    }

    public List<DiscoveredHub> getDiscoveredHubs() {
        List<DiscoveredHub> result = new ArrayList<>();
        synchronized (hosts) {
            for (HostEntry entry : hosts.values()) {
                if (entry.chosen == null) continue;
                result.add(new DiscoveredHub(entry.hubName, entry.chosen, entry.tlsPort, entry.nioPort,
                    entry.filePort, entry.pulsePort, entry.activeUsers));
            }
        }
        return result;
    }

    public void stop() {
        running = false;
        if (listenerThread != null) {
            listenerThread.interrupt();
        }
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }
}
