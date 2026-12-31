package com.studyhub.ui;

import com.studyhub.common.NetworkConfig;
import com.studyhub.common.PacketLogEvent;
import com.studyhub.nio.MessageFramer;
import com.studyhub.security.TlsAuthClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Encapsulates the client's NIO {@link SocketChannel}, length-prefixed framing,
 * background reader/writer loops, and TLS-backed auto-reconnect lifecycle.
 */
public class NioClientConnection {

    private final LoginDiscoveryDialog.SessionData session;
    private final Consumer<PacketLogEvent> telemetry;
    private final Consumer<String> frameHandler;
    private final Runnable onConnected;
    private final Consumer<Boolean> onReconnectBanner;
    private final Runnable onReconnected;
    private final Runnable onStateChanged;

    private final MessageFramer framer = new MessageFramer();
    private final ExecutorService writes = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Workspace-Writer");
        t.setDaemon(true);
        return t;
    });

    private SocketChannel nioChannel;
    private Thread nioReaderThread;
    private volatile boolean connected = false;
    private volatile boolean intentionalDisconnect = false;
    private volatile boolean reconnectInProgress = false;
    private Timer reconnectTimer;
    private int reconnectAttempt = 0;

    public NioClientConnection(
        LoginDiscoveryDialog.SessionData session,
        Consumer<PacketLogEvent> telemetry,
        Consumer<String> frameHandler,
        Runnable onConnected,
        Consumer<Boolean> onReconnectBanner,
        Runnable onReconnected,
        Runnable onStateChanged
    ) {
        this.session = session;
        this.telemetry = telemetry != null ? telemetry : e -> {};
        this.frameHandler = frameHandler;
        this.onConnected = onConnected;
        this.onReconnectBanner = onReconnectBanner;
        this.onReconnected = onReconnected;
        this.onStateChanged = onStateChanged;
    }

    public boolean isConnected() {
        return connected;
    }

    public boolean isIntentionalDisconnect() {
        return intentionalDisconnect;
    }

    public int getReconnectAttempt() {
        return reconnectAttempt;
    }

    public void connect() {
        new Thread(() -> {
            try {
                nioChannel = SocketChannel.open();
                nioChannel.socket().connect(
                    new InetSocketAddress(session.host, session.nioPort),
                    NetworkConfig.TCP_SOCKET_TIMEOUT_MS
                );
                connected = true;
                notifyStateChanged();

                telemetry.accept(new PacketLogEvent(
                    PacketLogEvent.Module.NIO_SELECTOR,
                    PacketLogEvent.Direction.TX,
                    "NIO SocketChannel Connected",
                    "Connected to " + session.host + ":" + session.nioPort
                ));

                if (onConnected != null) onConnected.run();
                startReader();
            } catch (Exception e) {
                telemetry.accept(new PacketLogEvent(
                    PacketLogEvent.Module.NIO_SELECTOR,
                    PacketLogEvent.Direction.INTERNAL,
                    "NIO Connect Failed",
                    e.getMessage()
                ));
                SwingUtilities.invokeLater(this::handleDisconnected);
            }
        }, "NIO-Client-Worker").start();
    }

    public void sendFrame(String payload) {
        SocketChannel channel = nioChannel;
        if (!connected || intentionalDisconnect || channel == null || !channel.isOpen()) return;
        ByteBuffer buffer = framer.frameMessage(payload);
        try {
            writes.execute(() -> {
                try {
                    if (channel != nioChannel || intentionalDisconnect) return;
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    telemetry.accept(new PacketLogEvent(
                        PacketLogEvent.Module.NIO_SELECTOR,
                        PacketLogEvent.Direction.TX,
                        "Sent Framed Packet",
                        payload.startsWith("HELLO|") ? "HELLO|[session redacted]" : payload,
                        framer.getBufferInspectionSummary()
                    ));
                } catch (IOException e) {
                    SwingUtilities.invokeLater(this::handleDisconnected);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Window is closing.
        }
    }

    public void disconnect() {
        intentionalDisconnect = true;
        connected = false;
        notifyStateChanged();
        if (reconnectTimer != null) reconnectTimer.stop();
        closeChannel();
        writes.shutdownNow();
    }

    private void startReader() {
        if (nioReaderThread != null && nioReaderThread.isAlive()) return;
        nioReaderThread = new Thread(() -> {
            ByteBuffer readBuf = ByteBuffer.allocate(NetworkConfig.NIO_BUFFER_CAPACITY);
            while (connected && nioChannel != null && nioChannel.isOpen()) {
                try {
                    readBuf = MessageFramer.ensureWritable(readBuf);
                    int read = nioChannel.read(readBuf);
                    if (read == -1) break;
                    if (read > 0) {
                        List<String> frames = framer.extractFrames(readBuf);
                        for (String frame : frames) {
                            frameHandler.accept(frame);
                        }
                    }
                } catch (Exception e) {
                    break;
                }
            }
            connected = false;
            notifyStateChanged();
            if (!intentionalDisconnect) {
                SwingUtilities.invokeLater(this::handleDisconnected);
            }
        }, "NIO-Client-Reader");
        nioReaderThread.setDaemon(true);
        nioReaderThread.start();
    }

    private void handleDisconnected() {
        if (intentionalDisconnect) return;
        connected = false;
        notifyStateChanged();
        reconnectAttempt = 0;
        if (onReconnectBanner != null) onReconnectBanner.accept(true);

        if (reconnectTimer == null) {
            reconnectTimer = new Timer(NetworkConfig.RECONNECT_INTERVAL_MS, e -> attemptReconnect());
        }
        if (!reconnectTimer.isRunning()) {
            reconnectTimer.start();
        }
    }

    private void attemptReconnect() {
        if (reconnectInProgress || intentionalDisconnect) return;
        reconnectInProgress = true;
        reconnectAttempt++;
        if (onReconnectBanner != null) onReconnectBanner.accept(true);

        new Thread(() -> {
            boolean restored = false;
            try {
                TlsAuthClient authClient = new TlsAuthClient(session.host, session.tlsPort, telemetry);
                TlsAuthClient.AuthResult result = (session.passwordSha256 == null || session.passwordSha256.isEmpty())
                    ? null
                    : authClient.authenticateHashed(session.username, session.passwordSha256);

                if (result != null && result.success && !intentionalDisconnect) {
                    session.certificateDetails = result.certificateDetails;
                    session.sessionToken = result.sessionToken;
                    session.aesKeyBase64 = result.aesKeyBase64;

                    SocketChannel fresh = SocketChannel.open();
                    fresh.socket().connect(
                        new InetSocketAddress(session.host, session.nioPort),
                        NetworkConfig.TCP_SOCKET_TIMEOUT_MS
                    );
                    if (intentionalDisconnect) {
                        fresh.close();
                        return;
                    }
                    closeChannel();
                    nioChannel = fresh;
                    connected = true;
                    notifyStateChanged();
                    restored = true;

                    telemetry.accept(new PacketLogEvent(
                        PacketLogEvent.Module.NIO_SELECTOR,
                        PacketLogEvent.Direction.TX,
                        "NIO Session Restored",
                        "Re-authenticated over TLS " + session.tlsPort + " and re-opened SocketChannel on "
                            + session.host + ":" + session.nioPort
                    ));
                }
            } catch (Exception e) {
                telemetry.accept(new PacketLogEvent(
                    PacketLogEvent.Module.NIO_SELECTOR,
                    PacketLogEvent.Direction.INTERNAL,
                    "Reconnect Attempt Failed",
                    e.getMessage()
                ));
            }

            final boolean ok = restored;
            SwingUtilities.invokeLater(() -> {
                reconnectInProgress = false;
                if (intentionalDisconnect) {
                    closeChannel();
                    return;
                }
                if (ok) {
                    if (reconnectTimer != null) reconnectTimer.stop();
                    if (onReconnectBanner != null) onReconnectBanner.accept(false);
                    if (onConnected != null) onConnected.run();
                    startReader();
                    if (onReconnected != null) onReconnected.run();
                }
            });
        }, "NIO-Reconnect").start();
    }

    private void closeChannel() {
        try {
            if (nioChannel != null && nioChannel.isOpen()) {
                nioChannel.close();
            }
        } catch (IOException ignored) {}
    }

    private void notifyStateChanged() {
        if (onStateChanged != null) {
            SwingUtilities.invokeLater(onStateChanged);
        }
    }
}
