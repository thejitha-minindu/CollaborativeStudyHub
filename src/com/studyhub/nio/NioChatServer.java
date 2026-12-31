package com.studyhub.nio;

import com.studyhub.common.DataPersistenceManager;
import com.studyhub.common.NetworkConfig;
import com.studyhub.common.PacketLogEvent;
import com.studyhub.common.ProtocolConstants;
import com.studyhub.concurrent.ResourceConcurrentEngine;
import com.studyhub.concurrent.SafeRoomRegistry;
import com.studyhub.transfer.SharedFileRecord;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [MEMBER 1: Java NIO Non-Blocking Multiplexing]
 * Non-blocking multiplexed chat and event coordination server.
 * Operates a single-threaded Selector event loop on Port 9000 for OP_ACCEPT, OP_READ, and OP_WRITE.
 *
 * <p>Every accepted frame is additionally journalled to the disk persistence engine, and each
 * successful {@code JOIN} replays the last {@value NetworkConfig#HISTORY_REPLAY_LIMIT} persisted
 * messages over the same {@link SocketChannel} so late joiners land in a fully populated room.</p>
 */
public class NioChatServer {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[\\w\\-\\.~:/?#\\[\\]@!$&'()*+,;=%]+", Pattern.CASE_INSENSITIVE);

    private final int port;
    private final SafeRoomRegistry registry;
    private final DataPersistenceManager persistence;
    private final ResourceConcurrentEngine concurrentEngine;
    private final Consumer<PacketLogEvent> telemetrySink;
    private final MessageFramer framer = new MessageFramer();

    private final Map<String, ClientChannelContext> contextsByUsername = new ConcurrentHashMap<>();
    private final Set<ClientChannelContext> allContexts = ConcurrentHashMap.newKeySet();
    private final java.util.Queue<ClientChannelContext> pendingWriteOps = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private long lastIdleSweepMs = System.currentTimeMillis();

    private Selector selector;
    private ServerSocketChannel serverChannel;
    private Thread eventLoopThread;
    private volatile boolean running = false;

    public NioChatServer(SafeRoomRegistry registry, ResourceConcurrentEngine concurrentEngine, Consumer<PacketLogEvent> telemetrySink) {
        this(NetworkConfig.NIO_CHAT_PORT, registry, concurrentEngine, telemetrySink);
    }

    public NioChatServer(int port, SafeRoomRegistry registry, ResourceConcurrentEngine concurrentEngine, Consumer<PacketLogEvent> telemetrySink) {
        this.port = port;
        this.registry = registry;
        this.persistence = registry != null ? registry.getPersistence() : DataPersistenceManager.getInstance();
        this.concurrentEngine = concurrentEngine;
        this.telemetrySink = telemetrySink != null ? telemetrySink : e -> {};
    }

    public MessageFramer getFramer() {
        return framer;
    }

    public void start() throws IOException {
        selector = Selector.open();
        serverChannel = ServerSocketChannel.open();
        serverChannel.configureBlocking(false);
        serverChannel.setOption(StandardSocketOptions.SO_REUSEADDR, true);
        serverChannel.bind(new InetSocketAddress(port));
        serverChannel.register(selector, SelectionKey.OP_ACCEPT);

        running = true;
        eventLoopThread = new Thread(this::runEventLoop, "NIO-Selector-EventLoop");
        eventLoopThread.start();

        telemetrySink.accept(new PacketLogEvent(
            PacketLogEvent.Module.NIO_SELECTOR,
            PacketLogEvent.Direction.INTERNAL,
            "NIO Selector Started",
            "Single-threaded event loop bound to Port " + port + " (OP_ACCEPT registered) | History replay enabled"
        ));
    }

    private void drainPendingWriteOps() {
        ClientChannelContext ctx;
        while ((ctx = pendingWriteOps.poll()) != null) {
            SocketChannel ch = ctx.getChannel();
            if (ch != null && ch.isOpen() && !ctx.getOutboundQueue().isEmpty()) {
                SelectionKey key = ch.keyFor(selector);
                if (key != null && key.isValid()) {
                    key.interestOps(key.interestOps() | SelectionKey.OP_WRITE);
                }
            }
        }
    }

    private void runEventLoop() {
        while (running) {
            try {
                drainPendingWriteOps();
                int readyChannels = selector.select(500);
                if (!running) break;
                drainPendingWriteOps();

                long now = System.currentTimeMillis();
                if (now - lastIdleSweepMs >= 30_000L) {
                    lastIdleSweepMs = now;
                    for (String[] idle : registry.markIdleSessions(NetworkConfig.SESSION_IDLE_TIMEOUT_MS)) {
                        broadcastPresenceUpdate(idle[0], idle[1], ProtocolConstants.STATUS_IDLE);
                    }
                }

                if (readyChannels == 0) continue;

                Set<SelectionKey> selectedKeys = selector.selectedKeys();
                Iterator<SelectionKey> keyIterator = selectedKeys.iterator();

                while (keyIterator.hasNext()) {
                    SelectionKey key = keyIterator.next();
                    keyIterator.remove();

                    if (!key.isValid()) {
                        continue;
                    }

                    if (key.isAcceptable()) {
                        handleAccept(key);
                    } else if (key.isReadable()) {
                        handleRead(key);
                    } else if (key.isWritable()) {
                        handleWrite(key);
                    }
                }
            } catch (Exception e) {
                if (running) {
                    telemetrySink.accept(new PacketLogEvent(
                        PacketLogEvent.Module.NIO_SELECTOR,
                        PacketLogEvent.Direction.INTERNAL,
                        "Selector Loop Warning",
                        e.getMessage()
                    ));
                }
            }
        }
    }

    private void handleAccept(SelectionKey key) {
        try {
            ServerSocketChannel ssc = (ServerSocketChannel) key.channel();
            SocketChannel clientChannel = ssc.accept();
            if (clientChannel != null) {
                clientChannel.configureBlocking(false);
                ClientChannelContext ctx = new ClientChannelContext(clientChannel);
                clientChannel.register(selector, SelectionKey.OP_READ, ctx);
                allContexts.add(ctx);

                telemetrySink.accept(new PacketLogEvent(
                    PacketLogEvent.Module.NIO_SELECTOR,
                    PacketLogEvent.Direction.RX,
                    "OP_ACCEPT Handled",
                    "Accepted client: " + clientChannel.getRemoteAddress(),
                    framer.getBufferInspectionSummary()
                ));
            }
        } catch (IOException e) {
            telemetrySink.accept(new PacketLogEvent(
                PacketLogEvent.Module.NIO_SELECTOR,
                PacketLogEvent.Direction.INTERNAL,
                "Accept Error",
                e.getMessage()
            ));
        }
    }

    private void handleRead(SelectionKey key) {
        ClientChannelContext ctx = (ClientChannelContext) key.attachment();
        SocketChannel channel = (SocketChannel) key.channel();
        ByteBuffer readBuffer = ctx.getReadBuffer();

        try {
            int bytesRead = channel.read(readBuffer);
            if (bytesRead == -1) {
                disconnectClient(key, ctx);
                return;
            }

            if (bytesRead > 0) {
                List<String> frames = framer.extractFrames(readBuffer);
                for (String frame : frames) {
                    processInboundFrame(ctx, frame);
                }

                telemetrySink.accept(new PacketLogEvent(
                    PacketLogEvent.Module.NIO_SELECTOR,
                    PacketLogEvent.Direction.RX,
                    "OP_READ Handled",
                    "Read " + bytesRead + " bytes from " + (ctx.getUsername() != null ? ctx.getUsername() : channel.getRemoteAddress()),
                    framer.getBufferInspectionSummary()
                ));
            }
        } catch (IOException | IllegalArgumentException e) {
            disconnectClient(key, ctx);
        }
    }

    private void handleWrite(SelectionKey key) {
        ClientChannelContext ctx = (ClientChannelContext) key.attachment();
        SocketChannel channel = (SocketChannel) key.channel();

        try {
            ByteBuffer buffer;
            while ((buffer = ctx.getOutboundQueue().peek()) != null) {
                channel.write(buffer);
                if (buffer.hasRemaining()) {
                    // Channel socket send buffer is full; keep OP_WRITE set and return to selector
                    return;
                }
                ctx.getOutboundQueue().poll();
            }

            // All queued buffers sent; clear OP_WRITE interest to avoid busy-spin
            key.interestOps(key.interestOps() & ~SelectionKey.OP_WRITE);

        } catch (IOException | IllegalArgumentException e) {
            disconnectClient(key, ctx);
        }
    }

    private void processInboundFrame(ClientChannelContext ctx, String frame) {
        String[] parts = frame.split(ProtocolConstants.DELIMITER_REGEX, -1);
        if (parts.length == 0) return;

        String cmd = parts[0];

        switch (cmd) {
            case ProtocolConstants.CMD_HELLO:
                if (parts.length >= 3) {
                    String token = parts[1].trim();
                    String username = parts[2].trim();
                    SafeRoomRegistry.UserSession session = registry.getSessionByToken(token);

                    if (session != null && session.getUsername().equalsIgnoreCase(username)) {
                        ctx.setUsername(session.getUsername());
                        ctx.setSessionToken(token);
                        ctx.setCurrentRoom(session.getCurrentRoom());
                        ctx.setAuthenticated(true);
                        ctx.setRole(session.getRole());
                        try {
                            if (ctx.getChannel().getRemoteAddress() instanceof InetSocketAddress isa) {
                                session.setRemoteAddress(isa.getAddress());
                            }
                        } catch (IOException ignored) {}
                        session.updatePulseTimestamp();
                        registry.addUserToRoom(session.getUsername(), session.getCurrentRoom());

                        ClientChannelContext previous = contextsByUsername.put(session.getUsername().toLowerCase(), ctx);
                        if (previous != null && previous != ctx) {
                            disconnectClient(previous.getChannel().keyFor(selector), previous);
                        }

                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER +
                            "Welcome back to StudyHub, " + session.getDisplayName() + "! Role: " + session.getRole());

                        // Hand the client the full workspace snapshot: rooms, pinned banner,
                        // last 50 persisted messages and every file already in the room vault.
                        sendRoomList(ctx);
                        sendPinnedMessage(ctx, session.getCurrentRoom());
                        sendHistoryBatch(ctx, session.getCurrentRoom());
                        sendVaultList(ctx, session.getCurrentRoom());
                        sendRoomCollaborationSnapshot(ctx, session.getCurrentRoom());

                        broadcastUserList(session.getCurrentRoom());
                    } else {
                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER + "Auth failed or token expired.");
                    }
                }
                break;

            case "UPDATE_PROFILE":
                if (ctx.isAuthenticated() && parts.length >= 2) {
                    String name = DataPersistenceManager.decodeField(parts[1]).trim();
                    if (!name.isEmpty() && name.length() <= 48 && registry.updateProfile(ctx.getUsername(), name, null)) {
                        SafeRoomRegistry.UserSession profile = registry.getSessionByToken(ctx.getSessionToken());
                        if (profile != null) profile.setDisplayName(name);
                        sendDirectMessage(ctx, "PROFILE_UPDATED|" + DataPersistenceManager.encodeField(name));
                        broadcastUserList(ctx.getCurrentRoom());
                    }
                }
                break;

            case ProtocolConstants.CMD_JOIN:
                if (parts.length >= 2 && ctx.isAuthenticated()) {
                    String oldRoom = ctx.getCurrentRoom();
                    String newRoom = parts[1].trim();
                    if (!requireExistingRoom(ctx, newRoom)) break;
                    ctx.setCurrentRoom(newRoom);
                    registry.switchRoom(ctx.getUsername(), newRoom);

                    broadcastUserList(oldRoom);
                    broadcastUserList(newRoom);

                    // Late joiner bootstrap: pinned banner + persisted transcript + vault index
                    sendPinnedMessage(ctx, newRoom);
                    sendHistoryBatch(ctx, newRoom);
                    sendVaultList(ctx, newRoom);
                    sendRoomCollaborationSnapshot(ctx, newRoom);

                    sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER + "Joined room " + newRoom
                        + ". Replaying last " + NetworkConfig.HISTORY_REPLAY_LIMIT + " messages.");
                }
                break;

            case ProtocolConstants.CMD_HISTORY:
                if (parts.length >= 2 && ctx.isAuthenticated() && requireExistingRoom(ctx, parts[1].trim())) {
                    sendHistoryBatch(ctx, parts[1].trim());
                }
                break;

            case ProtocolConstants.CMD_CREATE_ROOM:
                if (parts.length >= 2 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!room.matches(ProtocolConstants.ROOM_NAME_REGEX)) {
                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
                            + "Room names use # followed by up to 32 letters, digits, - or _.");
                        break;
                    }
                    String topic = parts.length >= 3 ? DataPersistenceManager.decodeField(parts[2].trim()) : "";
                    boolean created = registry.createRoom(room, topic);
                    broadcastRoomList();
                    sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
                        + (created ? "Created study room " + room : "Room " + room + " already exists - joined instead"));
                    if (!created) {
                        sendHistoryBatch(ctx, room);
                    }
                }
                break;

            case ProtocolConstants.CMD_SET_TOPIC:
                if (parts.length >= 3 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!isModerator(ctx)) {
                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
                            + "Only moderators can change a room topic.");
                        break;
                    }
                    if (!requireExistingRoom(ctx, room)) break;
                    String topic = DataPersistenceManager.decodeField(parts[2].trim());
                    registry.setRoomTopic(room, topic);
                    broadcastRoomList();
                }
                break;

            case ProtocolConstants.CMD_PIN:
                if (parts.length >= 2 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    String payload = parts.length >= 3 ? parts[2].trim() : "";
                    String role = ctx.getRole();

                    // Pinning AND clearing (empty payload) are both moderator-only actions.
                    if (!isModerator(ctx)) {
                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
                            + (payload.isEmpty() ? "Only moderators can unpin a room message."
                                                 : "Only moderators can pin messages to a room."));
                        break;
                    }
                    if (!requireExistingRoom(ctx, room)) break;

                    registry.setRoomPinned(room, payload);
                    broadcastToRoom(room, ProtocolConstants.EVT_PINNED + ProtocolConstants.DELIMITER + room
                        + ProtocolConstants.DELIMITER + payload);

                    telemetrySink.accept(new PacketLogEvent(
                        PacketLogEvent.Module.NIO_SELECTOR,
                        PacketLogEvent.Direction.TX,
                        payload.isEmpty() ? "Pinned Message Cleared" : "Message Pinned To Room",
                        "Room: " + room + " | By: " + ctx.getUsername() + " (" + role + ")"
                    ));
                }
                break;

            case ProtocolConstants.CMD_MSG:
                if (parts.length >= 4 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    String encFlag = parts[2].trim();
                    // Trailing field is the optional reply reference ("sender|snippet|time", escaped).
                    boolean hasReplyRef = parts.length >= 5;
                    String replyRef = hasReplyRef ? parts[parts.length - 1].trim() : "";
                    String content = joinRange(parts, 3, hasReplyRef ? parts.length - 1 : parts.length);
                    String time = LocalTime.now().format(TIME_FMT);
                    String sender = ctx.getUsername();
                    String role = ctx.getRole();

                    String broadcastPayload = ProtocolConstants.EVT_CHAT + ProtocolConstants.DELIMITER +
                        room + ProtocolConstants.DELIMITER +
                        sender + ProtocolConstants.DELIMITER +
                        encFlag + ProtocolConstants.DELIMITER +
                        content + ProtocolConstants.DELIMITER +
                        time + ProtocolConstants.DELIMITER +
                        replyRef;

                    broadcastToRoom(room, broadcastPayload);

                    // Append-only transcript on disk (survives restarts)
                    persistence.appendMessage(room, sender, role, encFlag, content, replyRef, time);

                    // Notify authenticated users sitting in other rooms so unread badges light up
                    notifyOtherRooms(room, sender);

                    // If PLAIN text and contains URL, asynchronously trigger LinkPreviewCallable
                    if (ProtocolConstants.ENC_PLAIN.equalsIgnoreCase(encFlag)) {
                        Matcher matcher = URL_PATTERN.matcher(content);
                        if (matcher.find()) {
                            submitLinkPreviewTask(room, matcher.group(), sender, role, encFlag, time);
                        }
                    }
                }
                break;

            case ProtocolConstants.CMD_LINK_PREVIEW:
                if (parts.length >= 3 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    String url = DataPersistenceManager.decodeField(parts[2].trim());
                    if (requireExistingRoom(ctx, room) && URL_PATTERN.matcher(url).matches()) {
                        submitLinkPreviewTask(room, url, ctx.getUsername(), ctx.getRole(),
                            ProtocolConstants.ENC_PLAIN, LocalTime.now().format(TIME_FMT));
                    }
                }
                break;

            case ProtocolConstants.CMD_DM_HISTORY:
                if (parts.length >= 2 && ctx.isAuthenticated()) {
                    String peer = parts[1].trim();
                    String dmKey = DataPersistenceManager.dmRoomKey(ctx.getUsername(), peer);
                    sendHistoryBatch(ctx, dmKey, "DM:" + peer);
                }
                break;

            case ProtocolConstants.CMD_TIMER:
                if (parts.length >= 3 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    String action = parts[2].trim();
                    int durationSec = 0;
                    if (parts.length >= 4 && !parts[3].trim().isEmpty()) {
                        try { durationSec = Math.max(0, Math.min(7200, Integer.parseInt(parts[3].trim()))); }
                        catch (NumberFormatException ignored) {}
                    }
                    String label = parts.length >= 5 ? DataPersistenceManager.decodeField(parts[4].trim()) : "Focus";
                    SafeRoomRegistry.RoomTimerState timer = registry.updateRoomTimer(room, action, durationSec, label);
                    broadcastToRoom(room, formatTimerFrame(room, timer));
                }
                break;

            case ProtocolConstants.CMD_POLL_CREATE:
                if (parts.length >= 6 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    String question = DataPersistenceManager.decodeField(parts[2].trim());
                    int correctIdx = -1;
                    try { correctIdx = Integer.parseInt(parts[3].trim()); } catch (NumberFormatException ignored) {}
                    List<String> options = new java.util.ArrayList<>();
                    for (int i = 4; i < parts.length && options.size() < 8; i++) {
                        String opt = DataPersistenceManager.decodeField(parts[i].trim());
                        if (!opt.isEmpty()) options.add(opt);
                    }
                    if (!question.isEmpty() && options.size() >= 2) {
                        SafeRoomRegistry.PollRecord poll = registry.createPoll(room, ctx.getUsername(), question, correctIdx, options);
                        broadcastPollUpdate(poll);
                    }
                }
                break;

            case ProtocolConstants.CMD_POLL_VOTE:
                if (parts.length >= 4 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    String pollId = parts[2].trim();
                    int optIdx;
                    try { optIdx = Integer.parseInt(parts[3].trim()); } catch (NumberFormatException e) { break; }
                    SafeRoomRegistry.PollRecord poll = registry.votePoll(room, pollId, ctx.getUsername(), optIdx);
                    if (poll != null) broadcastPollUpdate(poll);
                }
                break;

            case ProtocolConstants.CMD_TASK_ADD:
                if (parts.length >= 3 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    String text = DataPersistenceManager.decodeField(parts[2].trim());
                    if (!text.isEmpty() && text.length() <= 200) {
                        registry.addTask(room, ctx.getUsername(), text);
                        broadcastTaskList(room);
                    }
                }
                break;

            case ProtocolConstants.CMD_TASK_TOGGLE:
                if (parts.length >= 3 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    if (registry.toggleTask(room, parts[2].trim())) {
                        broadcastTaskList(room);
                    }
                }
                break;

            case ProtocolConstants.CMD_TASK_DELETE:
                if (parts.length >= 3 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    if (registry.deleteTask(room, parts[2].trim())) {
                        broadcastTaskList(room);
                    }
                }
                break;

            case ProtocolConstants.CMD_WB_STROKE:
                if (parts.length >= 5 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    String colorHex = parts[2].trim();
                    String width = parts[3].trim();
                    String points = parts[4].trim();
                    if (points.length() > 16000) break;
                    String strokeWire = ProtocolConstants.EVT_WB_STROKE + ProtocolConstants.DELIMITER + room
                        + ProtocolConstants.DELIMITER + colorHex + ProtocolConstants.DELIMITER + width
                        + ProtocolConstants.DELIMITER + points;
                    registry.addWhiteboardStroke(room, strokeWire);
                    broadcastToRoom(room, strokeWire);
                }
                break;

            case ProtocolConstants.CMD_WB_CLEAR:
                if (parts.length >= 2 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    registry.clearWhiteboard(room);
                    broadcastToRoom(room, ProtocolConstants.EVT_WB_CLEAR + ProtocolConstants.DELIMITER + room);
                }
                break;

            case ProtocolConstants.CMD_WB_SYNC:
                if (parts.length >= 2 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    if (!requireExistingRoom(ctx, room)) break;
                    for (String stroke : registry.getWhiteboardStrokes(room)) {
                        sendDirectMessage(ctx, stroke);
                    }
                }
                break;

            case ProtocolConstants.CMD_DELETE_FILE:
                if (parts.length >= 3 && ctx.isAuthenticated()) {
                    String room = parts[1].trim();
                    String filename = DataPersistenceManager.decodeField(parts[2]);
                    String fileId = parts.length >= 4 ? DataPersistenceManager.decodeField(parts[3]).trim() : "";
                    if (!requireExistingRoom(ctx, room)) break;
                    SharedFileRecord record = !fileId.isEmpty()
                        ? registry.findFile(room, fileId)
                        : registry.findFile(room, filename);
                    if (record == null) {
                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
                            + filename + " is no longer in this room.");
                        break;
                    }
                    // Only the person who shared the file, or a moderator, may delete it.
                    if (!isModerator(ctx) && !record.getUploader().equalsIgnoreCase(ctx.getUsername())) {
                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
                            + "Only the uploader or a moderator can delete " + record.getFilename() + ".");
                        break;
                    }
                    registry.removeFileRecord(record);
                    java.io.File stored = new java.io.File(new java.io.File(NetworkConfig.SHARED_STORAGE_DIR,
                        com.studyhub.transfer.FileNameUtils.roomDirName(room)), record.getStoredFilename());
                    String outcome = "Deleted " + stored.getPath();
                    try {
                        java.nio.file.Files.deleteIfExists(stored.toPath());
                    } catch (IOException e) {
                        // e.g. still open by a running download on Windows; it is already unlisted.
                        outcome = "Unlisted; stored file could not be removed yet: " + e.getMessage();
                    }
                    String escapedName = DataPersistenceManager.encodeField(record.getFilename());
                    broadcastToRoom(room, ProtocolConstants.EVT_FILE_REMOVED + ProtocolConstants.DELIMITER + room
                        + ProtocolConstants.DELIMITER + escapedName + ProtocolConstants.DELIMITER + ctx.getUsername()
                        + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(record.getFileId()));
                    // Append-only history: record the removal so replays hide the earlier file card.
                    persistence.appendHistory(room, new DataPersistenceManager.HistoryEntry(
                        ProtocolConstants.HIST_FILE_REMOVED, LocalTime.now().format(TIME_FMT), ctx.getUsername(),
                        ctx.getRole(), ProtocolConstants.ENC_PLAIN, escapedName, record.getFileId()));
                    telemetrySink.accept(new PacketLogEvent(PacketLogEvent.Module.NIO_SELECTOR,
                        PacketLogEvent.Direction.TX, "File Deleted",
                        "Room: " + room + " | " + record.getFilename() + " by " + ctx.getUsername() + " | " + outcome));
                }
                break;

            case ProtocolConstants.CMD_DM:
                if (parts.length >= 4 && ctx.isAuthenticated()) {
                    String targetUser = parts[1].trim();
                    String encFlag = parts[2].trim();
                    String content = joinRange(parts, 3, parts.length);
                    String time = LocalTime.now().format(TIME_FMT);
                    String sender = ctx.getUsername();

                    String dmKey = DataPersistenceManager.dmRoomKey(sender, targetUser);
                    persistence.appendMessage(dmKey, sender, ctx.getRole(), encFlag, content, "", time);

                    ClientChannelContext targetCtx = contextsByUsername.get(targetUser.toLowerCase());
                    String toSender = ProtocolConstants.EVT_CHAT + ProtocolConstants.DELIMITER +
                        "DM:" + targetUser + ProtocolConstants.DELIMITER +
                        sender + ProtocolConstants.DELIMITER +
                        encFlag + ProtocolConstants.DELIMITER +
                        content + ProtocolConstants.DELIMITER +
                        time + ProtocolConstants.DELIMITER + "";
                    sendDirectMessage(ctx, toSender);
                    if (targetCtx != null && targetCtx != ctx) {
                        String toTarget = ProtocolConstants.EVT_CHAT + ProtocolConstants.DELIMITER +
                            "DM:" + sender + ProtocolConstants.DELIMITER +
                            sender + ProtocolConstants.DELIMITER +
                            encFlag + ProtocolConstants.DELIMITER +
                            content + ProtocolConstants.DELIMITER +
                            time + ProtocolConstants.DELIMITER + "";
                        sendDirectMessage(targetCtx, toTarget);
                    } else if (targetCtx == null) {
                        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
                            + targetUser + " is offline — message saved to DM history.");
                    }
                }
                break;

            default:
                break;
        }
    }

    // ------------------------------------------------------------------
    // Workspace snapshot helpers (rooms / pins / history / vault)
    // ------------------------------------------------------------------

    private void sendRoomCollaborationSnapshot(ClientChannelContext ctx, String room) {
        SafeRoomRegistry.RoomTimerState timer = registry.getRoomTimer(room);
        if (timer != null && !"IDLE".equals(timer.state)) {
            sendDirectMessage(ctx, formatTimerFrame(room, timer));
        }
        sendTaskList(ctx, room);
        for (SafeRoomRegistry.PollRecord poll : registry.getRoomPolls(room)) {
            sendDirectMessage(ctx, formatPollFrame(poll, ctx.getUsername()));
        }
    }

    private static String formatTimerFrame(String room, SafeRoomRegistry.RoomTimerState timer) {
        return ProtocolConstants.EVT_TIMER_SYNC + ProtocolConstants.DELIMITER + room
            + ProtocolConstants.DELIMITER + timer.state
            + ProtocolConstants.DELIMITER + timer.endEpochMs
            + ProtocolConstants.DELIMITER + timer.remainingSec
            + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(timer.label);
    }

    private static String formatPollFrame(SafeRoomRegistry.PollRecord poll, String forUser) {
        int[] counts = poll.counts();
        Integer myVote = forUser == null ? null : poll.votes.get(forUser.toLowerCase());
        StringBuilder sb = new StringBuilder();
        sb.append(ProtocolConstants.EVT_POLL_UPDATE)
            .append(ProtocolConstants.DELIMITER).append(poll.room)
            .append(ProtocolConstants.DELIMITER).append(poll.pollId)
            .append(ProtocolConstants.DELIMITER).append(DataPersistenceManager.encodeField(poll.creator))
            .append(ProtocolConstants.DELIMITER).append(DataPersistenceManager.encodeField(poll.question))
            .append(ProtocolConstants.DELIMITER).append(poll.correctIdx)
            .append(ProtocolConstants.DELIMITER).append(poll.options.size());
        for (int i = 0; i < poll.options.size(); i++) {
            sb.append(ProtocolConstants.DELIMITER)
                .append(DataPersistenceManager.encodeField(poll.options.get(i)))
                .append(":")
                .append(counts[i]);
        }
        sb.append(ProtocolConstants.DELIMITER).append(myVote == null ? -1 : myVote);
        return sb.toString();
    }

    private void broadcastPollUpdate(SafeRoomRegistry.PollRecord poll) {
        for (ClientChannelContext target : allContexts) {
            if (target.isAuthenticated() && poll.room.equalsIgnoreCase(target.getCurrentRoom())) {
                sendDirectMessage(target, formatPollFrame(poll, target.getUsername()));
            }
        }
    }

    private String formatTaskListFrame(String room) {
        List<DataPersistenceManager.TaskRecord> list = registry.getTasks(room);
        StringBuilder sb = new StringBuilder();
        sb.append(ProtocolConstants.EVT_TASK_LIST)
            .append(ProtocolConstants.DELIMITER).append(room)
            .append(ProtocolConstants.DELIMITER).append(list.size());
        for (DataPersistenceManager.TaskRecord t : list) {
            sb.append(ProtocolConstants.DELIMITER).append(DataPersistenceManager.encodeField(t.toLine()));
        }
        return sb.toString();
    }

    private void sendTaskList(ClientChannelContext ctx, String room) {
        sendDirectMessage(ctx, formatTaskListFrame(room));
    }

    private void broadcastTaskList(String room) {
        broadcastToRoom(room, formatTaskListFrame(room));
    }

    /** {@code ROOM_LIST|<room>:<topic>|...} - one frame listing every persisted room. */
    public void sendRoomList(ClientChannelContext ctx) {
        StringBuilder sb = new StringBuilder(ProtocolConstants.EVT_ROOM_LIST);
        for (Map.Entry<String, String> entry : registry.getRoomTopics().entrySet()) {
            sb.append(ProtocolConstants.DELIMITER)
                .append(DataPersistenceManager.encodeField(entry.getKey()))
                .append(":")
                .append(DataPersistenceManager.encodeField(entry.getValue()));
        }
        sendDirectMessage(ctx, sb.toString());
    }

    public void broadcastRoomList() {
        for (ClientChannelContext ctx : allContexts) {
            if (ctx.isAuthenticated()) {
                sendRoomList(ctx);
            }
        }
    }

    /** {@code PINNED|<room>|<payload>} - empty payload clears the banner. */
    public void sendPinnedMessage(ClientChannelContext ctx, String room) {
        String payload = registry.getRoomPinned(room);
        if (payload != null && !payload.isEmpty()) {
            sendDirectMessage(ctx, ProtocolConstants.EVT_PINNED + ProtocolConstants.DELIMITER + room
                + ProtocolConstants.DELIMITER + payload);
        }
    }

    /**
     * {@code HISTORY_BATCH|<room>|<count>|<entry>|...} - replays the persisted transcript.
     * Each entry is an escaped {@code kind|timestamp|sender|role|encFlag|payload|replyRef} line.
     */
    public void sendHistoryBatch(ClientChannelContext ctx, String room) {
        sendHistoryBatch(ctx, room, room);
    }

    public void sendHistoryBatch(ClientChannelContext ctx, String storageKey, String wireRoomName) {
        List<DataPersistenceManager.HistoryEntry> entries =
            persistence.getRecentHistory(storageKey, NetworkConfig.HISTORY_REPLAY_LIMIT);

        StringBuilder sb = new StringBuilder();
        sb.append(ProtocolConstants.EVT_HISTORY_BATCH)
            .append(ProtocolConstants.DELIMITER).append(wireRoomName)
            .append(ProtocolConstants.DELIMITER).append(entries.size());
        for (DataPersistenceManager.HistoryEntry entry : entries) {
            // A history line has its own pipe-delimited fields. Escape the whole record
            // once more so it occupies exactly one field in the outer batch.
            sb.append(ProtocolConstants.DELIMITER).append(DataPersistenceManager.encodeField(entry.toLine()));
        }
        sendDirectMessage(ctx, sb.toString());

        if (!entries.isEmpty()) {
            telemetrySink.accept(new PacketLogEvent(
                PacketLogEvent.Module.NIO_SELECTOR,
                PacketLogEvent.Direction.TX,
                "HISTORY_BATCH Replayed",
                "Room: " + wireRoomName + " | Replayed " + entries.size() + " persisted messages to "
                    + (ctx.getUsername() != null ? ctx.getUsername() : "client")
            ));
        }
    }

    /** One {@code VAULT_LIST|<room>|...} frame per file already stored for the room. */
    public void sendVaultList(ClientChannelContext ctx, String room) {
        for (SharedFileRecord record : registry.getFilesForRoom(room)) {
            sendDirectMessage(ctx, ProtocolConstants.EVT_VAULT_LIST + ProtocolConstants.DELIMITER
                + room + ProtocolConstants.DELIMITER
                + DataPersistenceManager.encodeField(record.getFileId()) + ProtocolConstants.DELIMITER
                + DataPersistenceManager.encodeField(record.getFilename()) + ProtocolConstants.DELIMITER
                + DataPersistenceManager.encodeField(record.getStoredFilename()) + ProtocolConstants.DELIMITER
                + record.getFileSize() + ProtocolConstants.DELIMITER
                + DataPersistenceManager.encodeField(record.getSha256()) + ProtocolConstants.DELIMITER
                + DataPersistenceManager.encodeField(record.getUploader()) + ProtocolConstants.DELIMITER
                + DataPersistenceManager.encodeField(record.getTimestamp()));
        }
    }

    private static boolean isModerator(ClientChannelContext ctx) {
        return ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(ctx.getRole());
    }

    /**
     * Rooms come from the client, so never trust them: an unknown name would otherwise create
     * a phantom room with its own transcript file. Tells the client and returns false if missing.
     */
    private boolean requireExistingRoom(ClientChannelContext ctx, String room) {
        if (persistence.hasRoom(room)) return true;
        sendDirectMessage(ctx, ProtocolConstants.EVT_SYSTEM + ProtocolConstants.DELIMITER
            + "Room " + room + " does not exist.");
        return false;
    }

    /** Re-joins the fields of a frame that were split by the protocol delimiter. */
    private static String joinRange(String[] parts, int from, int to) {
        if (to <= from) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to && i < parts.length; i++) {
            if (i > from) sb.append(ProtocolConstants.DELIMITER);
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Broadcast helpers
    // ------------------------------------------------------------------

    public void broadcastToRoom(String room, String payload) {
        ByteBuffer buffer = framer.frameMessage(payload);
        for (ClientChannelContext ctx : allContexts) {
            if (ctx.isAuthenticated() && room.equalsIgnoreCase(ctx.getCurrentRoom())) {
                enqueueBuffer(ctx, buffer.duplicate());
            }
        }
    }

    public void notifyOtherRooms(String room, String sender) {
        String payload = ProtocolConstants.EVT_ROOM_ACTIVITY + ProtocolConstants.DELIMITER + room
            + ProtocolConstants.DELIMITER + sender;
        ByteBuffer buffer = framer.frameMessage(payload);
        for (ClientChannelContext ctx : allContexts) {
            if (ctx.isAuthenticated() && !room.equalsIgnoreCase(ctx.getCurrentRoom())) {
                enqueueBuffer(ctx, buffer.duplicate());
            }
        }
    }

    public void broadcastUserList(String room) {
        List<String> members = registry.getRoomMembers(room);
        StringBuilder sb = new StringBuilder();
        sb.append(ProtocolConstants.EVT_USER_LIST).append(ProtocolConstants.DELIMITER).append(room);
        for (String m : members) {
            SafeRoomRegistry.UserSession s = registry.getSessionByUsername(m);
            String status = (s != null) ? s.getPresenceStatus() : ProtocolConstants.STATUS_ONLINE;
            sb.append(ProtocolConstants.DELIMITER).append(m).append(":").append(status)
                .append(":").append(s != null ? s.getRole() : ProtocolConstants.ROLE_STUDENT)
                .append(":").append(java.util.Base64.getEncoder().encodeToString(
                    registry.getDisplayName(m).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
        broadcastToRoom(room, sb.toString());
    }

    public void broadcastPresenceUpdate(String room, String username, String status) {
        String payload = ProtocolConstants.EVT_PRESENCE_UPDATE + ProtocolConstants.DELIMITER +
            room + ProtocolConstants.DELIMITER +
            username + ProtocolConstants.DELIMITER +
            status;
        broadcastToRoom(room, payload);
    }

    private void submitLinkPreviewTask(String room, String url, String sender, String role, String encFlag, String time) {
        telemetrySink.accept(new PacketLogEvent(
            PacketLogEvent.Module.CONCURRENT_HTTP,
            PacketLogEvent.Direction.TX,
            "Link Preview Queued",
            "URL: " + url + " | Pool active=" + concurrentEngine.getActiveCount()
                + ", queued=" + concurrentEngine.getQueueSize()
                + ", completed=" + concurrentEngine.getCompletedTaskCount()
        ));
        concurrentEngine.execute(() -> {
            try {
                com.studyhub.concurrent.LinkPreview preview = new com.studyhub.concurrent.LinkPreviewCallable(url).call();
                String linkPayload = ProtocolConstants.EVT_LINK_CARD + ProtocolConstants.DELIMITER +
                    room + ProtocolConstants.DELIMITER +
                    preview.getRawUrl() + ProtocolConstants.DELIMITER +
                    preview.getHostIp() + ProtocolConstants.DELIMITER +
                    preview.getStatusCode() + ProtocolConstants.DELIMITER +
                    preview.getTitle();
                broadcastToRoom(room, linkPayload);
                persistence.appendHistory(room, new DataPersistenceManager.HistoryEntry(
                    ProtocolConstants.HIST_LINK, time, sender, role, encFlag,
                    preview.getRawUrl() + "|" + preview.getHostIp() + "|" + preview.getStatusCode() + "|" + preview.getTitle(), ""));
                telemetrySink.accept(new PacketLogEvent(
                    PacketLogEvent.Module.CONCURRENT_HTTP,
                    PacketLogEvent.Direction.RX,
                    "Link Preview Resolved",
                    "DNS=" + preview.getHostIp() + " | HTTP=" + preview.getStatusCode()
                        + " | Latency=" + preview.getLatencyMs() + "ms | " + preview.getTitle()
                ));
            } catch (Exception e) {
                telemetrySink.accept(new PacketLogEvent(
                    PacketLogEvent.Module.CONCURRENT_HTTP,
                    PacketLogEvent.Direction.INTERNAL,
                    "Link Preview Error",
                    e.getMessage()
                ));
            }
        });
    }

    public void broadcastFileAdded(String room, SharedFileRecord record) {
        String payload = ProtocolConstants.EVT_FILE_ADDED + ProtocolConstants.DELIMITER +
            room + ProtocolConstants.DELIMITER +
            record.getFilename() + ProtocolConstants.DELIMITER +
            record.getFileSize() + ProtocolConstants.DELIMITER +
            record.getUploader() + ProtocolConstants.DELIMITER +
            record.getSha256() + ProtocolConstants.DELIMITER +
            DataPersistenceManager.encodeField(record.getStoredFilename()) + ProtocolConstants.DELIMITER +
            DataPersistenceManager.encodeField(record.getFileId());
        broadcastToRoom(room, payload);
        notifyOtherRooms(room, record.getUploader());

        // Journal the file card with the room transcript so it replays for late joiners.
        persistence.appendHistory(room, new DataPersistenceManager.HistoryEntry(
            ProtocolConstants.HIST_FILE,
            LocalTime.now().format(TIME_FMT),
            record.getUploader(),
            registry.getRoleForUser(record.getUploader()),
            ProtocolConstants.ENC_PLAIN,
            record.getFilename() + "|" + record.getFileSize() + "|" + record.getUploader() + "|" + record.getSha256()
                + "|" + DataPersistenceManager.encodeField(record.getStoredFilename())
                + "|" + DataPersistenceManager.encodeField(record.getFileId()),
            ""));
    }

    public void broadcastFileAdded(String room, String filename, long size, String uploader, String sha256) {
        String payload = ProtocolConstants.EVT_FILE_ADDED + ProtocolConstants.DELIMITER +
            room + ProtocolConstants.DELIMITER +
            filename + ProtocolConstants.DELIMITER +
            size + ProtocolConstants.DELIMITER +
            uploader + ProtocolConstants.DELIMITER +
            sha256;
        broadcastToRoom(room, payload);

        // Journal the file card with the room transcript so it replays for late joiners.
        persistence.appendHistory(room, new DataPersistenceManager.HistoryEntry(
            ProtocolConstants.HIST_FILE,
            LocalTime.now().format(TIME_FMT),
            uploader,
            registry.getRoleForUser(uploader),
            ProtocolConstants.ENC_PLAIN,
            filename + "|" + size + "|" + uploader + "|" + sha256,
            ""));
    }

    public void sendDirectMessage(ClientChannelContext ctx, String payload) {
        ByteBuffer buffer = framer.frameMessage(payload);
        enqueueBuffer(ctx, buffer);
    }

    private void enqueueBuffer(ClientChannelContext ctx, ByteBuffer buffer) {
        ctx.queueMessage(buffer);
        pendingWriteOps.offer(ctx);
        if (selector != null && selector.isOpen()) {
            selector.wakeup();
        }
    }

    private void disconnectClient(SelectionKey key, ClientChannelContext ctx) {
        try {
            if (key != null) key.cancel();
            if (ctx.getChannel() != null) ctx.getChannel().close();
        } catch (Exception ignored) {}

        allContexts.remove(ctx);
        if (ctx.getUsername() != null) {
            if (contextsByUsername.remove(ctx.getUsername().toLowerCase(), ctx)) {
                String room = ctx.getCurrentRoom();
                registry.removeUserFromAllRooms(ctx.getUsername());
                if (room != null) broadcastUserList(room);
            }
        }

        telemetrySink.accept(new PacketLogEvent(
            PacketLogEvent.Module.NIO_SELECTOR,
            PacketLogEvent.Direction.INTERNAL,
            "Client Disconnected",
            "Closed channel for " + (ctx.getUsername() != null ? ctx.getUsername() : "anonymous")
        ));
    }

    public void stop() {
        running = false;
        if (selector != null) {
            selector.wakeup();
        }
        for (ClientChannelContext ctx : allContexts) {
            try {
                if (ctx.getChannel() != null) ctx.getChannel().close();
            } catch (Exception ignored) {}
        }
        allContexts.clear();
        contextsByUsername.clear();

        try {
            if (serverChannel != null && serverChannel.isOpen()) {
                serverChannel.close();
            }
            if (selector != null && selector.isOpen()) {
                selector.close();
            }
        } catch (Exception ignored) {}
    }

    /** Flushes the shared persistence engine (invoked from the server shutdown hook). */
    public void flushPersistence() {
        persistence.flush();
    }
}
