package com.studyhub.ui;

import com.studyhub.common.DataPersistenceManager;
import com.studyhub.common.NetworkConfig;
import com.studyhub.common.PacketLogEvent;
import com.studyhub.common.ProtocolConstants;
import com.studyhub.concurrent.ResourceConcurrentEngine;
import com.studyhub.nio.MessageFramer;
import com.studyhub.security.CryptoIntegrityService;
import com.studyhub.security.TlsAuthClient;
import com.studyhub.transfer.FileNameUtils;
import com.studyhub.transfer.FileTransferClient;
import com.studyhub.transfer.SharedFileRecord;
import com.studyhub.udp.PresencePulseService;
import com.studyhub.ui.theme.AvatarComponent;
import com.studyhub.ui.theme.ModernScrollBarUI;
import com.studyhub.ui.theme.PillButton;
import com.studyhub.ui.theme.RoundedPanel;
import com.studyhub.ui.theme.ThemeColors;
import com.studyhub.ui.theme.VectorIcon;
import com.studyhub.ui.theme.ToastNotification;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.event.ActionEvent;
import java.awt.event.AdjustmentEvent;
import java.awt.event.AdjustmentListener;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * [COLLABORATIVE STUDY HUB - MODERN PERSISTENT CLIENT]
 * Discord/Slack-inspired 3-pane collaboration workspace with custom Java2D rendering,
 * rich message cards (reply/quote + moderator pinning), unread room badges, toast alerts,
 * drag-and-drop file sharing with a local downloads manager, live chat/vault search and
 * an auto-reconnecting NIO SocketChannel session.
 */
public class MainHubFrame extends JFrame {

    private static final long serialVersionUID = 1L;

    private final LoginDiscoveryDialog.SessionData session;
    private final NetworkInspectorPanel inspectorPanel;
    private final MessageFramer framer = new MessageFramer();
    private final AtomicLong pulseSeq = new AtomicLong(System.currentTimeMillis());

    /** Dedicated pool for the asynchronous {@code FileSearchCallable} vault filter. */
    private final ResourceConcurrentEngine searchEngine = new ResourceConcurrentEngine(2);
    /** Bounded pool for file uploads/downloads. */
    private final FileTransferManager transferManager = new FileTransferManager();

    // NIO Client connection (framing, reader/writer loops, TLS auto-reconnect)
    private NioClientConnection nioConnection;

    // Room, DM & Navigation State
    private String currentRoom = ProtocolConstants.DEFAULT_ROOMS[0];
    private final List<String> roomList = new ArrayList<>();
    private final List<String> dmPeers = new ArrayList<>();
    private final Map<String, String> roomTopics = new LinkedHashMap<>();
    private final Map<String, Integer> unreadByRoom = new LinkedHashMap<>();
    private final JPanel roomsContainer = new JPanel();
    private final JPanel dmContainer = new JPanel();

    // Member & Vault Models
    private final DefaultListModel<MemberItem> membersModel = new DefaultListModel<>();
    private final JList<MemberItem> membersList = new JList<>(membersModel) {
        /** Empty state instead of a blank panel while nobody is listed. */
        @Override
        protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            if (getModel().getSize() > 0) return;
            java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
            g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(ThemeColors.TEXT_MUTED);
            g2.setFont(ThemeColors.FONT_BODY);
            int lineHeight = g2.getFontMetrics().getHeight();
            g2.drawString(nioConnection != null && nioConnection.isConnected() ? "No one is in this room yet." : "Connecting to workspace...", 2, lineHeight);
            if (nioConnection != null && nioConnection.isConnected()) g2.drawString("Invite friends to join you.", 2, lineHeight * 2);
            g2.dispose();
        }
    };

    private final DefaultListModel<SharedFileRecord> vaultModel = new DefaultListModel<>();
    private final JList<SharedFileRecord> vaultList = new JList<>(vaultModel);
    private final List<SharedFileRecord> allRoomFiles = new ArrayList<>();
    /** Our own uploads still waiting for the server's FILE_ADDED (EDT only), keyed by fileKey(). */
    private final Map<String, TransferCard> pendingUploadCards = new java.util.HashMap<>();
    /** Files we uploaded this session -> the original on this computer, so we can "Open" them. */
    private final Map<String, File> uploadedLocalFiles = new java.util.HashMap<>();

    // Feed & Composer
    /** Feed that always matches the viewport width, so messages wrap instead of scrolling sideways. */
    private final JPanel chatFeedPanel = new ScrollableFeed();
    private final JScrollPane chatScrollPane = new JScrollPane(chatFeedPanel);
    private final List<MessageCard> messageCards = new ArrayList<>();
    private final Component chatFiller = Box.createVerticalGlue();
    private final javax.swing.JTextArea messageInput = new javax.swing.JTextArea(1, 20) {
        /** Paints a "Message #room" hint while the composer is empty. */
        @Override
        protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            if (!getText().isEmpty()) return;
            java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
            g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(ThemeColors.TEXT_MUTED);
            g2.setFont(getFont());
            java.awt.Insets in = getInsets();
            java.awt.FontMetrics fm = g2.getFontMetrics();
            int y = in.top + fm.getAscent() + 2;
            String room = currentRoom == null ? "" : currentRoom;
            String hint = room.startsWith("DM:") ? "Message " + room.substring(3) : "Message " + room;
            g2.drawString(hint, in.left + 2, y);
            g2.dispose();
        }
    };
    private final PillButton sendBtn = new PillButton("Send");
    private final PillButton aesToggleBtn = new PillButton("", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.STATUS_ONLINE, 12);
    private final JLabel typingIndicatorLabel = new JLabel(" ");
    private final JLabel currentRoomHeaderLabel = new JLabel("#general");
    private final JLabel currentRoomTopicLabel = new JLabel("General study discussion and resource sharing");
    private PillButton newMessagesFloatBtn;

    // Banners
    private final JPanel topBannerHost = new JPanel();
    private final JPanel reconnectBanner = new JPanel(new BorderLayout(10, 0));
    private final JLabel reconnectLabel = new JLabel("Reconnecting to Study Hub...");
    private final RoundedPanel pinnedBanner = new RoundedPanel(10, ThemeColors.BG_CARD, ThemeColors.ACCENT_PRIMARY, 1);
    private final JLabel pinnedLabel = new JLabel(" ");
    private final JButton unpinBtn = new JButton(new VectorIcon(VectorIcon.Kind.CLOSE, 14, ThemeColors.TEXT_MUTED));
    private String pinnedPayload = "";

    // Reply / quote state
    private ReplyReference pendingReply = null;
    private final JPanel replyBanner = new JPanel(new BorderLayout(10, 0));
    private final JLabel replyLabel = new JLabel(" ");

    // Search (Ctrl+F)
    private final JPanel searchPanel = new JPanel(new BorderLayout(8, 0));
    private final JTextField searchField = new JTextField();
    private final JLabel searchCountLabel = new JLabel("");
    private String activeSearchQuery = "";

    // Phase 3 collaboration UI
    private StudyTimerBar studyTimerBar;
    private ChecklistPanel checklistPanel;
    private WhiteboardDialog whiteboardDialog;
    private final Map<String, PollCard> activePollCards = new LinkedHashMap<>();

    // Vault search (FileSearchCallable)
    private String pendingVaultQuery = "";
    private Timer vaultSearchTimer;
    private long vaultSearchGeneration;

    // Collapsible Inspector Drawer
    private JSplitPane verticalDrawerSplit;
    private boolean inspectorExpanded = false;
    private Timer drawerAnimation;
    private JLabel profileNameLabel;
    private AvatarComponent profileAvatar;
    private final JLabel emptyRoom = new JLabel("<html><h2>Welcome to the conversation</h2>Drop files here or start the conversation</html>");
    private final Map<String, String> memberNames = new LinkedHashMap<>();
    /** Roles from USER_LIST (username -> STUDENT / MODERATOR), for the MOD badge. */
    private final Map<String, String> memberRoles = new LinkedHashMap<>();
    /** Active typists mapped to expiry epoch ms, swept by a single reusable Timer. */
    private final Map<String, Long> activeTypists = new LinkedHashMap<>();
    private Timer typingSweepTimer;
    private final java.util.concurrent.ExecutorService pulses = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Workspace-Presence"); t.setDaemon(true); return t;
    });

    // Encryption & Tamper States
    private boolean aesEncryptionEnabled = true;
    private boolean simulateTamperEnabled = false;
    private Timer idlePulseTimer;
    private Timer typingDebounceTimer;
    private String lastSender = "";
    private String currentStatus = ProtocolConstants.STATUS_AVAILABLE;

    public static class MemberItem {
        public final String username;
        public final String status;
        public final String role;
        public final String displayName;

        public MemberItem(String username, String status, String role) { this(username, status, role, username); }
        public MemberItem(String username, String status, String role, String displayName) {
            this.displayName = displayName;
            this.username = username;
            this.status = status != null ? status : ProtocolConstants.STATUS_ONLINE;
            this.role = role != null ? role : ProtocolConstants.ROLE_STUDENT;
        }
    }

    /** Immutable snapshot of the message a composer reply refers to. */
    private static final class ReplyReference {
        final String sender;
        final String snippet;
        final String time;

        ReplyReference(String sender, String snippet, String time) {
            this.sender = sender;
            this.snippet = snippet;
            this.time = time != null ? time : "";
        }

        /**
         * Wire format. The three sub-fields are joined by '|', and the whole reference is then
         * escaped once more so it occupies exactly ONE protocol field. Without the outer escape
         * the server split it apart and glued sender/snippet onto the message body, which broke
         * decryption of every encrypted reply.
         */
        String toWire() {
            return DataPersistenceManager.encodeField(
                DataPersistenceManager.encodeField(sender)
                + "|" + DataPersistenceManager.encodeField(snippet)
                + "|" + DataPersistenceManager.encodeField(time));
        }

        static ReplyReference fromWire(String wire) {
            if (wire == null || wire.trim().isEmpty()) return null;
            // Undo the outer escape from toWire(); a legacy unescaped value passes through as-is.
            String[] parts = DataPersistenceManager.decodeField(wire).split(ProtocolConstants.DELIMITER_REGEX, -1);
            String sender = parts.length > 0 ? DataPersistenceManager.decodeField(parts[0]) : "";
            String snippet = parts.length > 1 ? DataPersistenceManager.decodeField(parts[1]) : "";
            String time = parts.length > 2 ? DataPersistenceManager.decodeField(parts[2]) : "";
            return sender.isEmpty() ? null : new ReplyReference(sender, snippet, time);
        }
    }

    public MainHubFrame(LoginDiscoveryDialog.SessionData session, NetworkInspectorPanel inspectorPanel) {
        super(session.workspaceName + " · StudyHub");
        this.session = session;
        this.inspectorPanel = inspectorPanel;

        for (String r : ProtocolConstants.DEFAULT_ROOMS) {
            roomList.add(r);
            roomTopics.put(r, DataPersistenceManager.defaultRoomTopic(r));
        }

        inspectorPanel.onTamperChanged(enabled -> {
            simulateTamperEnabled = enabled;
            if (enabled) ToastNotification.show(this, "Tamper simulation enabled", "Uploads will be rejected after a byte is changed. Disable in TLS & Crypto to resume.", ToastNotification.Type.WARNING);
        });
        nioConnection = new NioClientConnection(
            session,
            inspectorPanel::logEvent,
            this::handleInboundNioFrame,
            this::sendHelloAndJoin,
            visible -> SwingUtilities.invokeLater(() -> {
                reconnectLabel.setText("Reconnecting to Study Hub... (attempt " + nioConnection.getReconnectAttempt() + ")");
                showReconnectBanner(visible);
            }),
            () -> ToastNotification.show(MainHubFrame.this, "Reconnected",
                "Study Hub session restored - you are back in " + currentRoom, ToastNotification.Type.SUCCESS),
            membersList::repaint
        );
        buildDiscordLikeUI();
        connectToNioServer();
        startPresenceHeartbeat();
    }

    // =========================================================================
    // ROOT LAYOUT
    // =========================================================================
    private void buildDiscordLikeUI() {
        java.awt.Rectangle usable = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1280, usable.width - 24), Math.min(860, usable.height - 24));
        setMinimumSize(new Dimension(Math.min(1040, usable.width - 24), Math.min(620, usable.height - 24)));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        getContentPane().setBackground(ThemeColors.BG_CHAT);
        setLayout(new BorderLayout());

        // 3-Pane Workspace
        JPanel leftPane = buildLeftSidebar();
        JPanel centerPane = buildCenterStage();
        JPanel rightPane = buildRightSidebar();

        JSplitPane centerRightSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, centerPane, rightPane);
        centerRightSplit.setDividerLocation(780);
        centerRightSplit.setDividerSize(1);
        centerRightSplit.setBorder(null);

        JSplitPane mainHorizontalSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, centerRightSplit);
        mainHorizontalSplit.setDividerLocation(240);
        mainHorizontalSplit.setDividerSize(1);
        mainHorizontalSplit.setBorder(null);

        // Bottom Collapsible Inspector Drawer Split
        verticalDrawerSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, mainHorizontalSplit, inspectorPanel);
        verticalDrawerSplit.setDividerLocation(860); // Collapsed by default
        verticalDrawerSplit.setDividerSize(1);
        verticalDrawerSplit.setBorder(null);
        inspectorPanel.setVisible(false);

        add(buildTopBannerHost(), BorderLayout.NORTH);
        add(verticalDrawerSplit, BorderLayout.CENTER);

        installGlobalShortcuts();
        installWindowHooks();
    }

    private JPanel buildTopBannerHost() {
        topBannerHost.setLayout(new BoxLayout(topBannerHost, BoxLayout.Y_AXIS));
        topBannerHost.setBackground(ThemeColors.BG_RAIL);

        // --- Reconnecting banner (non-blocking, only shown while the link is down) ---
        reconnectBanner.setBackground(new Color(0x3A, 0x2F, 0x12));
        reconnectBanner.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, ThemeColors.STATUS_TYPING),
            BorderFactory.createEmptyBorder(8, 18, 8, 18)
        ));
        reconnectLabel.setFont(ThemeColors.FONT_BOLD);
        reconnectLabel.setForeground(ThemeColors.STATUS_TYPING);

        JLabel spinner = new JLabel(new VectorIcon(VectorIcon.Kind.ACTIVITY, 18, ThemeColors.STATUS_TYPING));
        spinner.setFont(new Font("Dialog", Font.BOLD, 15));
        spinner.setForeground(ThemeColors.STATUS_TYPING);

        reconnectBanner.add(spinner, BorderLayout.WEST);
        reconnectBanner.add(reconnectLabel, BorderLayout.CENTER);
        reconnectBanner.setVisible(false);

        // --- Pinned message banner ---
        pinnedBanner.setLayout(new BorderLayout(10, 0));
        pinnedBanner.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
        pinnedBanner.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createEmptyBorder(6, 14, 6, 14),
            BorderFactory.createEmptyBorder(6, 12, 6, 12)
        ));

        JLabel pinIcon = new JLabel("Pinned message", new VectorIcon(VectorIcon.Kind.PIN, 16, ThemeColors.ACCENT_PRIMARY), JLabel.LEFT);
        pinIcon.setFont(ThemeColors.FONT_BOLD);
        pinIcon.setForeground(ThemeColors.ACCENT_PRIMARY);

        pinnedLabel.setFont(ThemeColors.FONT_BODY);
        pinnedLabel.setForeground(ThemeColors.TEXT_PRIMARY);

        unpinBtn.setFont(ThemeColors.FONT_BOLD);
        unpinBtn.setForeground(ThemeColors.TEXT_MUTED);
        unpinBtn.setContentAreaFilled(false);
        unpinBtn.setBorderPainted(false);
        unpinBtn.setFocusPainted(false);
        unpinBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        unpinBtn.setToolTipText("Unpin");
        unpinBtn.addActionListener(e -> clearPinnedMessage());
        unpinBtn.setVisible(ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(session.role)); // moderator-only

        pinnedBanner.add(pinIcon, BorderLayout.WEST);
        pinnedBanner.add(pinnedLabel, BorderLayout.CENTER);
        pinnedBanner.add(unpinBtn, BorderLayout.EAST);
        pinnedBanner.setVisible(false);

        studyTimerBar = new StudyTimerBar(
            (action, durationSec, label) -> sendNioFrame(ProtocolConstants.CMD_TIMER + ProtocolConstants.DELIMITER
                + currentRoom + ProtocolConstants.DELIMITER + action + ProtocolConstants.DELIMITER
                + durationSec + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(label)),
            () -> ToastNotification.show(MainHubFrame.this, "Timer Complete",
                "Session finished in " + currentRoom + "!", ToastNotification.Type.INFO)
        );
        topBannerHost.add(reconnectBanner);
        topBannerHost.add(pinnedBanner);
        topBannerHost.add(studyTimerBar);
        return topBannerHost;
    }

    /**
     * Chat canvas layered pane: keeps the message scroll pane full-bleed while floating
     * the "jump to latest messages" pill above it.
     */
    private class ChatLayerPane extends JLayeredPane {
        private static final long serialVersionUID = 1L;

        @Override
        public void doLayout() {
            int w = getWidth();
            int h = getHeight();
            chatScrollPane.setBounds(0, 0, w, h);
            Dimension d = newMessagesFloatBtn.getPreferredSize();
            newMessagesFloatBtn.setBounds((w - d.width) / 2, h - d.height - 14, d.width, d.height);
        }

        @Override
        public Dimension getPreferredSize() {
            return chatScrollPane.getPreferredSize();
        }
    }

    private void installGlobalShortcuts() {
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_I, KeyEvent.CTRL_DOWN_MASK | KeyEvent.SHIFT_DOWN_MASK), "diagnostics");
        getRootPane().getActionMap().put("diagnostics", new AbstractAction() {
            public void actionPerformed(ActionEvent e) { toggleInspectorDrawer(); }
        });
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_F, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "focusMessageSearch");
        getRootPane().getActionMap().put("focusMessageSearch", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                toggleMessageSearch(true);
            }
        });
    }

    private void installWindowHooks() {
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdownNetworking();
                dispose();
                System.exit(0);
            }
        });
    }

    /** Stops every client-side networking task before the window goes away. */
    private void shutdownNetworking() {
        if (idlePulseTimer != null) idlePulseTimer.stop();
        if (typingDebounceTimer != null) typingDebounceTimer.stop();
        if (typingSweepTimer != null) typingSweepTimer.stop();
        if (vaultSearchTimer != null) vaultSearchTimer.stop();
        if (nioConnection != null) nioConnection.disconnect();
        SwingUtilities.invokeLater(membersList::repaint);
        if (drawerAnimation != null) drawerAnimation.stop();
        if (studyTimerBar != null) studyTimerBar.stopTimer();
        if (whiteboardDialog != null) whiteboardDialog.dispose();
        simulateTamperEnabled = false;
        inspectorPanel.resetTamper();
        pulses.shutdownNow();
        transferManager.shutdown();
        searchEngine.shutdown();
    }

    // =========================================================================
    // 1. LEFT SIDEBAR (Rooms + Unread Badges, Security Status, Profile)
    // =========================================================================
    private JPanel buildLeftSidebar() {
        JPanel left = new JPanel(new BorderLayout());
        left.setBackground(ThemeColors.BG_RAIL);
        left.setPreferredSize(new Dimension(240, 0));
        left.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, ThemeColors.BORDER_SUBTLE));

        // Top Hub Header
        JPanel topHubHeader = new JPanel();
        topHubHeader.setLayout(new BoxLayout(topHubHeader, BoxLayout.Y_AXIS));
        topHubHeader.setBackground(ThemeColors.BG_RAIL);
        topHubHeader.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, ThemeColors.BORDER_SUBTLE),
            BorderFactory.createEmptyBorder(12, 16, 12, 16)
        ));

        JPanel titleRow = new JPanel(new BorderLayout(8, 0)); titleRow.setOpaque(false);
        JLabel hubTitle = new JLabel(session.workspaceName);
        hubTitle.setToolTipText(session.workspaceName);
        hubTitle.setFont(ThemeColors.FONT_TITLE); hubTitle.setForeground(ThemeColors.TEXT_PRIMARY);
        PillButton connection = new PillButton("", ThemeColors.BG_RAIL, ThemeColors.BG_HOVER, ThemeColors.STATUS_ONLINE, 10);
        connection.setIcon(new VectorIcon(VectorIcon.Kind.LOCK, 17, ThemeColors.STATUS_ONLINE));
        connection.setToolTipText("Encrypted connection • Click for details");
        connection.getAccessibleContext().setAccessibleName("Connection security");
        connection.setPreferredSize(new Dimension(32, 32));
        connection.addActionListener(e -> showTlsCertDialog());
        titleRow.add(hubTitle, BorderLayout.CENTER); titleRow.add(connection, BorderLayout.EAST);
        topHubHeader.add(titleRow);
        if (session.hosting) {
            PillButton invite = new PillButton("Invite to workspace", ThemeColors.BG_RAIL, ThemeColors.BG_HOVER, ThemeColors.TEXT_MUTED, 10);
            invite.setIcon(new VectorIcon(VectorIcon.Kind.WIFI, 16, ThemeColors.TEXT_MUTED));
            invite.addActionListener(e -> showInviteDialog());
            topHubHeader.add(Box.createVerticalStrut(8)); topHubHeader.add(invite);
        }

        // Rooms Navigation Section
        JPanel roomsSection = new JPanel(new BorderLayout());
        roomsSection.setOpaque(false);
        roomsSection.setBorder(BorderFactory.createEmptyBorder(12, 10, 8, 10));

        JPanel roomsHeaderBar = new JPanel(new BorderLayout());
        roomsHeaderBar.setOpaque(false);
        roomsHeaderBar.setBorder(BorderFactory.createEmptyBorder(0, 6, 8, 6));

        JLabel roomsCategory = new JLabel("STUDY ROOMS");
        roomsCategory.setFont(ThemeColors.FONT_BOLD);
        roomsCategory.setForeground(ThemeColors.TEXT_MUTED);

        JButton addRoomBtn = new JButton("+");
        addRoomBtn.setFont(new Font("Dialog", Font.BOLD, 14));
        addRoomBtn.setForeground(ThemeColors.TEXT_MUTED);
        addRoomBtn.setContentAreaFilled(false);
        addRoomBtn.setBorderPainted(false);
        addRoomBtn.setFocusPainted(false);
        addRoomBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        addRoomBtn.setToolTipText("Create a persistent study room");
        addRoomBtn.addActionListener(e -> promptCreateRoom());

        roomsHeaderBar.add(roomsCategory, BorderLayout.WEST);
        roomsHeaderBar.add(addRoomBtn, BorderLayout.EAST);

        roomsContainer.setLayout(new BoxLayout(roomsContainer, BoxLayout.Y_AXIS));
        roomsContainer.setOpaque(false);
        dmContainer.setLayout(new BoxLayout(dmContainer, BoxLayout.Y_AXIS));
        dmContainer.setOpaque(false);
        refreshRoomsList();

        JPanel navColumn = new JPanel();
        navColumn.setLayout(new BoxLayout(navColumn, BoxLayout.Y_AXIS));
        navColumn.setOpaque(false);
        roomsContainer.setAlignmentX(Component.LEFT_ALIGNMENT);
        navColumn.add(roomsContainer);

        JPanel dmHeader = new JPanel(new BorderLayout());
        dmHeader.setOpaque(false);
        dmHeader.setAlignmentX(Component.LEFT_ALIGNMENT);
        dmHeader.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        dmHeader.setBorder(BorderFactory.createEmptyBorder(14, 6, 6, 6));
        JLabel dmLabel = new JLabel("DIRECT MESSAGES");
        dmLabel.setFont(ThemeColors.FONT_BOLD);
        dmLabel.setForeground(ThemeColors.TEXT_MUTED);
        dmHeader.add(dmLabel, BorderLayout.WEST);
        navColumn.add(dmHeader);
        dmContainer.setAlignmentX(Component.LEFT_ALIGNMENT);
        navColumn.add(dmContainer);
        navColumn.add(Box.createVerticalGlue());

        JScrollPane roomsScroll = new JScrollPane(navColumn);
        roomsScroll.setOpaque(false);
        roomsScroll.getViewport().setOpaque(false);
        roomsScroll.setBorder(null);
        roomsScroll.getVerticalScrollBar().setUI(new ModernScrollBarUI(4));

        roomsSection.add(roomsHeaderBar, BorderLayout.NORTH);
        roomsSection.add(roomsScroll, BorderLayout.CENTER);

        // Bottom User Profile Bar
        JPanel profileBar = buildUserProfileBar();

        left.add(topHubHeader, BorderLayout.NORTH);
        left.add(roomsSection, BorderLayout.CENTER);
        left.add(profileBar, BorderLayout.SOUTH);

        return left;
    }

    private JPanel buildUserProfileBar() {
        JPanel bar = new JPanel(new BorderLayout(0, 8));
        bar.setBackground(ThemeColors.BG_CARD);
        bar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, ThemeColors.BORDER_SUBTLE),
            BorderFactory.createEmptyBorder(10, 12, 10, 12)
        ));

        // User Avatar + Name + Role
        JPanel userPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        userPanel.setOpaque(false);

        AvatarComponent avatar = new AvatarComponent(session.username, 34, ThemeColors.STATUS_ONLINE, true);
        avatar.setIdentity(session.username, session.displayName);
        profileAvatar = avatar;

        JPanel namePanel = new JPanel();
        namePanel.setLayout(new BoxLayout(namePanel, BoxLayout.Y_AXIS));
        namePanel.setOpaque(false);

        String display = (session.displayName != null && !session.displayName.isEmpty()) ? session.displayName : session.username;
        JLabel usernameLabel = new JLabel(display);
        profileNameLabel = usernameLabel;
        usernameLabel.setFont(ThemeColors.FONT_HEADER);
        usernameLabel.setForeground(ThemeColors.TEXT_PRIMARY);

        JLabel roleBadge = new JLabel(ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(session.role) ? "Moderator" : "Member");
        roleBadge.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 6));
        roleBadge.setFont(new Font("Dialog", Font.BOLD, 9));
        roleBadge.setForeground(ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(session.role) ? ThemeColors.BADGE_MOD : ThemeColors.BADGE_STUDENT);

        namePanel.add(usernameLabel);
        namePanel.add(roleBadge);

        userPanel.add(avatar);
        userPanel.add(namePanel);

        PillButton settings = new PillButton("Settings", ThemeColors.BG_CARD, ThemeColors.BG_HOVER, ThemeColors.TEXT_MUTED, 10);
        settings.setIcon(new VectorIcon(VectorIcon.Kind.SETTINGS, 18, ThemeColors.TEXT_MUTED));
        settings.addActionListener(e -> showSettingsDialog());
        JPanel southPanel = new JPanel(new BorderLayout()); southPanel.setOpaque(false); southPanel.add(settings);

        bar.add(userPanel, BorderLayout.NORTH);
        bar.add(southPanel, BorderLayout.SOUTH);

        return bar;
    }

    private void refreshRoomsList() {
        roomsContainer.removeAll();
        for (String room : roomList) {
            boolean isActive = room.equalsIgnoreCase(currentRoom);
            Integer unread = unreadByRoom.get(room);

            RoundedPanel roomCard = new RoundedPanel(8, isActive ? ThemeColors.BG_HOVER : ThemeColors.BG_RAIL);
            roomCard.setLayout(new BorderLayout(8, 0));
            roomCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
            roomCard.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
            roomCard.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            JLabel hash = new JLabel("#");
            hash.setFont(new Font("Dialog", Font.BOLD, 14));
            hash.setForeground(isActive ? ThemeColors.ACCENT_PRIMARY : ThemeColors.TEXT_MUTED);

            JLabel name = new JLabel(room.replace("#", ""));
            name.setFont(isActive ? ThemeColors.FONT_BOLD : ThemeColors.FONT_BODY);
            name.setForeground(isActive ? ThemeColors.TEXT_PRIMARY : ThemeColors.TEXT_MUTED);

            roomCard.add(hash, BorderLayout.WEST);
            roomCard.add(name, BorderLayout.CENTER);

            if (unread != null && unread > 0 && !isActive) {
                JLabel badge = new JLabel(" " + unread + " ");
                badge.setFont(new Font("Dialog", Font.BOLD, 10));
                badge.setForeground(ThemeColors.TEXT_PRIMARY);
                badge.setOpaque(true);
                badge.setBackground(ThemeColors.STATUS_DANGER);
                badge.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
                roomCard.add(badge, BorderLayout.EAST);
            }

            roomCard.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (!room.equalsIgnoreCase(currentRoom)) {
                        switchRoom(room);
                    }
                }
            });

            roomsContainer.add(roomCard);
            roomsContainer.add(Box.createVerticalStrut(3));
        }
        dmContainer.removeAll();
        for (String peer : dmPeers) {
            String dmKey = "DM:" + peer;
            boolean isActive = dmKey.equalsIgnoreCase(currentRoom);
            Integer unread = unreadByRoom.get(dmKey);
            RoundedPanel dmCard = new RoundedPanel(8, isActive ? ThemeColors.BG_HOVER : ThemeColors.BG_RAIL);
            dmCard.setLayout(new BorderLayout(8, 0));
            dmCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
            dmCard.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));
            dmCard.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            JLabel at = new JLabel("@");
            at.setFont(new Font("Dialog", Font.BOLD, 13));
            at.setForeground(isActive ? ThemeColors.ACCENT_PRIMARY : ThemeColors.TEXT_MUTED);
            JLabel name = new JLabel(displayNameFor(peer));
            name.setFont(isActive ? ThemeColors.FONT_BOLD : ThemeColors.FONT_BODY);
            name.setForeground(isActive ? ThemeColors.TEXT_PRIMARY : ThemeColors.TEXT_MUTED);
            dmCard.add(at, BorderLayout.WEST);
            dmCard.add(name, BorderLayout.CENTER);
            if (unread != null && unread > 0 && !isActive) {
                JLabel badge = new JLabel(" " + unread + " ");
                badge.setFont(new Font("Dialog", Font.BOLD, 10));
                badge.setForeground(ThemeColors.TEXT_PRIMARY);
                badge.setOpaque(true);
                badge.setBackground(ThemeColors.STATUS_DANGER);
                badge.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
                dmCard.add(badge, BorderLayout.EAST);
            }
            dmCard.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (!dmKey.equalsIgnoreCase(currentRoom)) {
                        switchRoom(dmKey);
                    }
                }
            });
            dmContainer.add(dmCard);
            dmContainer.add(Box.createVerticalStrut(3));
        }
        roomsContainer.revalidate();
        roomsContainer.repaint();
        dmContainer.revalidate();
        dmContainer.repaint();
    }

    private void promptCreateRoom() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        JTextField nameField = new JTextField(18);
        JTextField topicField = new JTextField(18);
        panel.add(new JLabel("Room name (e.g. #operating-systems):"));
        panel.add(nameField);
        panel.add(Box.createVerticalStrut(6));
        panel.add(new JLabel("Room topic / description:"));
        panel.add(topicField);

        int res = JOptionPane.showConfirmDialog(this, panel, "Create Persistent Study Room",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);

        if (res == JOptionPane.OK_OPTION && !nameField.getText().trim().isEmpty()) {
            String raw = nameField.getText().trim();
            String roomFormatted = (raw.startsWith("#") ? raw : "#" + raw).replace(' ', '-');
            if (!roomFormatted.matches(ProtocolConstants.ROOM_NAME_REGEX)) {
                ToastNotification.show(this, "Invalid room name",
                    "Use up to 32 letters, digits, - or _ (e.g. operating-systems).", ToastNotification.Type.WARNING);
                return;
            }
            String topic = topicField.getText().trim();

            // Ask the server to persist the room - it answers with a fresh ROOM_LIST.
            sendNioFrame(ProtocolConstants.CMD_CREATE_ROOM + ProtocolConstants.DELIMITER
                + roomFormatted + ProtocolConstants.DELIMITER
                + DataPersistenceManager.encodeField(topic));

            if (!containsIgnoreCase(roomList, roomFormatted)) {
                roomList.add(roomFormatted);
                roomTopics.put(roomFormatted, topic.isEmpty() ? DataPersistenceManager.defaultRoomTopic(roomFormatted) : topic);
                refreshRoomsList();
            }
            ToastNotification.show(this, "Study Room Created",
                roomFormatted + " is now stored on the server and survives restarts.", ToastNotification.Type.SUCCESS);
        }
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String s : list) {
            if (s.equalsIgnoreCase(value)) return true;
        }
        return false;
    }

    private void toggleInspectorDrawer() { setDiagnostics(!inspectorExpanded); }

    private void setDiagnostics(boolean expanded) {
        inspectorExpanded = expanded;
        if (drawerAnimation != null) drawerAnimation.stop();
        if (expanded) inspectorPanel.setVisible(true);
        if (!expanded) { simulateTamperEnabled = false; inspectorPanel.resetTamper(); }
        int target = Math.max(200, verticalDrawerSplit.getHeight() - (expanded ? 275 : 0));
        drawerAnimation = new Timer(15, e -> {
            int current = verticalDrawerSplit.getDividerLocation();
            int distance = target - current;
            if (Math.abs(distance) < 4) {
                verticalDrawerSplit.setDividerLocation(target);
                if (!expanded) inspectorPanel.setVisible(false);
                ((Timer)e.getSource()).stop();
            } else verticalDrawerSplit.setDividerLocation(current + distance / 3 + Integer.signum(distance));
        });
        drawerAnimation.start();
    }

    // =========================================================================
    // 2. CENTER STAGE (Rich Message Stream, Pinned Banner, Search & Composer)
    // =========================================================================
    private JPanel buildCenterStage() {
        JPanel center = new JPanel(new BorderLayout());
        center.setBackground(ThemeColors.BG_CHAT);

        // Top Room Header
        JPanel topHeader = new JPanel(new BorderLayout(12, 0));
        topHeader.setBackground(ThemeColors.BG_CHAT);
        topHeader.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, ThemeColors.BORDER_SUBTLE),
            BorderFactory.createEmptyBorder(10, 20, 10, 20)
        ));

        JPanel titlePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        titlePanel.setOpaque(false);

        currentRoomHeaderLabel.setFont(new Font("Dialog", Font.BOLD, 15));
        currentRoomHeaderLabel.setForeground(ThemeColors.TEXT_PRIMARY);

        JLabel divider = new JLabel("|");
        divider.setForeground(ThemeColors.TEXT_MUTED);

        currentRoomTopicLabel.setFont(ThemeColors.FONT_MUTED);
        currentRoomTopicLabel.setForeground(ThemeColors.TEXT_MUTED);
        if (isModerator(session.username)) {
            currentRoomTopicLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            currentRoomTopicLabel.setToolTipText("Click to edit room topic");
            currentRoomTopicLabel.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (currentRoom.startsWith("DM:")) return;
                    String current = roomTopics.getOrDefault(currentRoom, "");
                    String updated = (String) JOptionPane.showInputDialog(MainHubFrame.this,
                        "Topic for " + currentRoom + ":", "Edit Room Topic",
                        JOptionPane.PLAIN_MESSAGE, null, null, current);
                    if (updated != null && !updated.trim().equals(current)) {
                        sendNioFrame(ProtocolConstants.CMD_SET_TOPIC + ProtocolConstants.DELIMITER
                            + currentRoom + ProtocolConstants.DELIMITER
                            + DataPersistenceManager.encodeField(updated.trim()));
                    }
                }
            });
        }

        titlePanel.add(currentRoomHeaderLabel);
        titlePanel.add(divider);
        titlePanel.add(currentRoomTopicLabel);

        // Action Pills (Search + Share File + Tamper Toggle)
        JPanel actionPills = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actionPills.setOpaque(false);

        PillButton timerBtn = new PillButton("Timer", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_MUTED, 14);
        timerBtn.setFont(ThemeColors.FONT_MUTED);
        timerBtn.setToolTipText("Synced room Pomodoro timer");
        timerBtn.addActionListener(e -> { if (studyTimerBar != null) studyTimerBar.toggleOpen(); });

        PillButton pollBtn = new PillButton("Poll", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_MUTED, 14);
        pollBtn.setFont(ThemeColors.FONT_MUTED);
        pollBtn.setToolTipText("Create a live poll or quiz");
        pollBtn.addActionListener(e -> promptCreatePoll());

        PillButton boardBtn = new PillButton("Board", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_MUTED, 14);
        boardBtn.setFont(ThemeColors.FONT_MUTED);
        boardBtn.setToolTipText("Open collaborative room whiteboard");
        boardBtn.addActionListener(e -> openWhiteboard());

        PillButton searchBtn = new PillButton("Search", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_MUTED, 14);
        searchBtn.setFont(ThemeColors.FONT_MUTED);
        searchBtn.setIcon(new VectorIcon(VectorIcon.Kind.SEARCH, 16, ThemeColors.TEXT_MUTED));
        searchBtn.setToolTipText("Search messages (Ctrl+F)");
        searchBtn.addActionListener(e -> toggleMessageSearch(!searchPanel.isVisible()));

        PillButton shareFileTopBtn = new PillButton("Share File", ThemeColors.ACCENT_PRIMARY, ThemeColors.ACCENT_HOVER, ThemeColors.TEXT_PRIMARY, 14);
        shareFileTopBtn.setIcon(new VectorIcon(VectorIcon.Kind.FOLDER, 16, ThemeColors.TEXT_PRIMARY));
        shareFileTopBtn.addActionListener(e -> chooseAndUploadFile());

        actionPills.add(timerBtn);
        actionPills.add(pollBtn);
        actionPills.add(boardBtn);
        actionPills.add(searchBtn);
        actionPills.add(shareFileTopBtn);

        JPanel titles = new JPanel(new BorderLayout(0, 4)); titles.setOpaque(false);
        titles.add(currentRoomHeaderLabel, BorderLayout.NORTH); titles.add(currentRoomTopicLabel, BorderLayout.CENTER);
        topHeader.add(titles, BorderLayout.CENTER);
        topHeader.add(actionPills, BorderLayout.EAST);

        // Message search bar (Ctrl+F)
        searchPanel.setOpaque(false);
        searchPanel.setBorder(BorderFactory.createEmptyBorder(6, 20, 6, 20));
        searchField.setFont(ThemeColors.FONT_BODY);
        searchField.setBackground(ThemeColors.BG_INPUT);
        searchField.setForeground(ThemeColors.TEXT_PRIMARY);
        searchField.setCaretColor(ThemeColors.TEXT_PRIMARY);
        searchField.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(ThemeColors.BORDER_SUBTLE, 1),
            BorderFactory.createEmptyBorder(4, 8, 4, 8)
        ));
        searchField.setToolTipText("Filter and highlight messages in this room (Esc to close)");
        searchField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyReleased(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    toggleMessageSearch(false);
                    return;
                }
                applyMessageSearch(searchField.getText().trim());
            }
        });

        JButton closeSearchBtn = new JButton(new VectorIcon(VectorIcon.Kind.CLOSE, 14, ThemeColors.TEXT_MUTED));
        closeSearchBtn.setFont(ThemeColors.FONT_BOLD);
        closeSearchBtn.setForeground(ThemeColors.TEXT_MUTED);
        closeSearchBtn.setContentAreaFilled(false);
        closeSearchBtn.setBorderPainted(false);
        closeSearchBtn.setFocusPainted(false);
        closeSearchBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        closeSearchBtn.addActionListener(e -> toggleMessageSearch(false));

        searchCountLabel.setFont(ThemeColors.FONT_MUTED);
        searchCountLabel.setForeground(ThemeColors.TEXT_MUTED);
        searchCountLabel.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));

        JPanel searchRow = new JPanel(new BorderLayout(6, 0));
        searchRow.setOpaque(false);
        searchRow.add(searchField, BorderLayout.CENTER);
        searchRow.add(searchCountLabel, BorderLayout.EAST);
        searchRow.add(closeSearchBtn, BorderLayout.WEST);

        searchPanel.add(searchRow, BorderLayout.CENTER);
        searchPanel.setVisible(false);

        JPanel headerHost = new JPanel(new BorderLayout());
        headerHost.setBackground(ThemeColors.BG_CHAT);
        headerHost.add(topHeader, BorderLayout.NORTH);
        headerHost.add(searchPanel, BorderLayout.SOUTH);

        // Chat Message Feed (layered so the "jump to latest" pill can float)
        chatFeedPanel.setLayout(new BoxLayout(chatFeedPanel, BoxLayout.Y_AXIS));
        chatFeedPanel.setBackground(ThemeColors.BG_CHAT);
        chatFeedPanel.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));
        if (chatFeedPanel.getComponentCount() == 0) {
            addEmptyRoomState();
        }
        chatFeedPanel.add(chatFiller);

        chatScrollPane.setBackground(ThemeColors.BG_CHAT);
        chatScrollPane.getViewport().setBackground(ThemeColors.BG_CHAT);
        chatScrollPane.setBorder(null);
        chatScrollPane.getVerticalScrollBar().setUI(new ModernScrollBarUI(6));
        chatScrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        chatScrollPane.getVerticalScrollBar().setUnitIncrement(24);
        // Re-wrap every message when the chat area changes width (window resize, inspector drawer).
        chatScrollPane.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
            private int lastWidth = -1;
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                int width = chatScrollPane.getViewport().getWidth();
                if (width == lastWidth) return;
                lastWidth = width;
                for (MessageCard card : messageCards) card.renderText(activeSearchQuery);
                chatFeedPanel.revalidate();
            }
        });

        newMessagesFloatBtn = new PillButton("↓ New messages", ThemeColors.ACCENT_PRIMARY, ThemeColors.ACCENT_HOVER, ThemeColors.TEXT_PRIMARY, 14);
        newMessagesFloatBtn.setFont(ThemeColors.FONT_MUTED);
        newMessagesFloatBtn.setVisible(false);
        newMessagesFloatBtn.addActionListener(e -> scrollToBottom());

        JLayeredPane chatLayer = new ChatLayerPane();
        chatLayer.add(chatScrollPane, JLayeredPane.DEFAULT_LAYER);
        chatLayer.add(newMessagesFloatBtn, JLayeredPane.PALETTE_LAYER);

        installDropTarget(chatScrollPane);

        // Smart scroll detection
        chatScrollPane.getVerticalScrollBar().addAdjustmentListener(new AdjustmentListener() {
            @Override
            public void adjustmentValueChanged(AdjustmentEvent e) {
                JScrollBar bar = chatScrollPane.getVerticalScrollBar();
                int extent = bar.getModel().getExtent();
                int max = bar.getMaximum();
                int value = bar.getValue();
                boolean atBottom = (value + extent >= max - 50);
                if (newMessagesFloatBtn != null) {
                    newMessagesFloatBtn.setVisible(!atBottom);
                }
            }
        });

        // Bottom Composer Container
        JPanel bottomContainer = buildComposerSection();

        center.add(headerHost, BorderLayout.NORTH);
        center.add(chatLayer, BorderLayout.CENTER);
        center.add(bottomContainer, BorderLayout.SOUTH);

        return center;
    }

    private JPanel buildComposerSection() {
        JPanel container = new JPanel();
        container.setLayout(new BoxLayout(container, BoxLayout.Y_AXIS));
        container.setBackground(ThemeColors.BG_CHAT);
        container.setBorder(BorderFactory.createEmptyBorder(4, 16, 14, 16));

        // Typing indicator row
        JPanel typingRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        typingRow.setOpaque(false);
        typingIndicatorLabel.setFont(ThemeColors.FONT_MUTED);
        typingIndicatorLabel.setForeground(ThemeColors.STATUS_TYPING);
        typingRow.add(typingIndicatorLabel);

        // Reply / quote banner
        replyBanner.setOpaque(false);
        replyBanner.setBorder(BorderFactory.createEmptyBorder(4, 2, 4, 2));
        replyBanner.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));

        replyLabel.setFont(ThemeColors.FONT_MUTED);
        replyLabel.setForeground(ThemeColors.TEXT_MUTED);

        JButton cancelReplyBtn = new JButton(new VectorIcon(VectorIcon.Kind.CLOSE, 14, ThemeColors.TEXT_MUTED));
        cancelReplyBtn.setFont(ThemeColors.FONT_BOLD);
        cancelReplyBtn.setForeground(ThemeColors.TEXT_MUTED);
        cancelReplyBtn.setContentAreaFilled(false);
        cancelReplyBtn.setBorderPainted(false);
        cancelReplyBtn.setFocusPainted(false);
        cancelReplyBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        cancelReplyBtn.addActionListener(e -> clearPendingReply());

        replyBanner.add(replyLabel, BorderLayout.CENTER);
        replyBanner.add(cancelReplyBtn, BorderLayout.EAST);
        replyBanner.setVisible(false);

        // Input pill container
        RoundedPanel inputCard = new RoundedPanel(18, ThemeColors.BG_INPUT, ThemeColors.BORDER_SUBTLE, 1);
        inputCard.setLayout(new BorderLayout(8, 0));
        inputCard.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));

        // + Attach File Button
        JButton attachBtn = new JButton("+");
        attachBtn.setFont(new Font("Dialog", Font.BOLD, 18));
        attachBtn.setForeground(ThemeColors.TEXT_MUTED);
        attachBtn.setContentAreaFilled(false);
        attachBtn.setBorderPainted(false);
        attachBtn.setFocusPainted(false);
        attachBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        attachBtn.setToolTipText("Share a file (or just drag files onto the chat)");
        attachBtn.addActionListener(e -> chooseAndUploadFile());

        // Message multi-line text input (Enter sends, Shift+Enter inserts newline)
        messageInput.setFont(ThemeColors.FONT_BODY);
        messageInput.setBackground(ThemeColors.BG_INPUT);
        messageInput.setForeground(ThemeColors.TEXT_PRIMARY);
        messageInput.setCaretColor(ThemeColors.TEXT_PRIMARY);
        messageInput.setLineWrap(true);
        messageInput.setWrapStyleWord(true);
        messageInput.setBorder(BorderFactory.createEmptyBorder(6, 2, 6, 2));
        messageInput.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                if (e.getKeyChar() != '\n') handleComposerTyping();
            }
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ENTER && !e.isShiftDown()) {
                    e.consume();
                    sendMessage();
                } else if (e.getKeyCode() == KeyEvent.VK_ENTER && e.isShiftDown()) {
                    e.consume();
                    messageInput.insert("\n", messageInput.getCaretPosition());
                }
            }
        });
        JScrollPane composerScroll = new JScrollPane(messageInput);
        composerScroll.setBorder(null);
        composerScroll.setOpaque(false);
        composerScroll.getViewport().setOpaque(false);
        composerScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        composerScroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        composerScroll.setPreferredSize(new Dimension(200, 34));
        composerScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 96));

        // Right side options (AES Toggle + Send Pill)
        JPanel rightTools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        rightTools.setOpaque(false);

        aesToggleBtn.setIcon(new VectorIcon(VectorIcon.Kind.LOCK, 17, ThemeColors.STATUS_ONLINE));
        aesToggleBtn.setPreferredSize(new Dimension(34, 32));
        aesToggleBtn.setToolTipText("Message encryption enabled (workspace key)");
        aesToggleBtn.getAccessibleContext().setAccessibleName("Toggle message encryption");
        aesToggleBtn.addActionListener(e -> {
            aesEncryptionEnabled = !aesEncryptionEnabled;
            aesToggleBtn.setIcon(new VectorIcon(aesEncryptionEnabled ? VectorIcon.Kind.LOCK : VectorIcon.Kind.UNLOCK,
                17, aesEncryptionEnabled ? ThemeColors.STATUS_ONLINE : ThemeColors.STATUS_TYPING));
            aesToggleBtn.setToolTipText(aesEncryptionEnabled ? "Message encryption enabled (workspace key)" : "Message encryption disabled");
        });

        sendBtn.addActionListener(e -> sendMessage());

        rightTools.add(aesToggleBtn);
        rightTools.add(sendBtn);

        inputCard.add(attachBtn, BorderLayout.WEST);
        inputCard.add(composerScroll, BorderLayout.CENTER);
        inputCard.add(rightTools, BorderLayout.EAST);

        container.add(typingRow);
        container.add(replyBanner);
        container.add(Box.createVerticalStrut(4));
        container.add(inputCard);

        return container;
    }

    // =========================================================================
    // 3. RIGHT SIDEBAR (Online Members & Searchable Room Study Vault)
    // =========================================================================
    private JPanel buildRightSidebar() {
        JPanel right = new JPanel(new GridLayout(2, 1, 0, 1));
        right.setBackground(ThemeColors.BG_PANEL);
        right.setPreferredSize(new Dimension(250, 0));
        right.setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, ThemeColors.BORDER_SUBTLE));

        // 1. Members Panel
        JPanel membersPanel = new JPanel(new BorderLayout());
        membersPanel.setBackground(ThemeColors.BG_PANEL);
        membersPanel.setBorder(BorderFactory.createEmptyBorder(12, 14, 8, 14));

        JLabel membersHeader = new JLabel("MEMBERS IN ROOM");
        membersHeader.setFont(ThemeColors.FONT_BOLD);
        membersHeader.setForeground(ThemeColors.TEXT_MUTED);
        membersHeader.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));

        membersList.setBackground(ThemeColors.BG_PANEL);
        membersList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        membersList.setCellRenderer(new MemberCellRenderer());
        membersList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    int idx = membersList.locationToIndex(e.getPoint());
                    if (idx >= 0) openDirectMessageWith(membersModel.getElementAt(idx));
                }
            }
            @Override public void mousePressed(MouseEvent e) { maybeShowMemberMenu(e); }
            @Override public void mouseReleased(MouseEvent e) { maybeShowMemberMenu(e); }
            private void maybeShowMemberMenu(MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int idx = membersList.locationToIndex(e.getPoint());
                if (idx < 0) return;
                membersList.setSelectedIndex(idx);
                MemberItem item = membersModel.getElementAt(idx);
                if (item == null || item.username.equalsIgnoreCase(session.username)) return;
                JPopupMenu menu = new JPopupMenu();
                JMenuItem dm = new JMenuItem("Send Direct Message");
                dm.addActionListener(ev -> openDirectMessageWith(item));
                menu.add(dm);
                menu.show(membersList, e.getX(), e.getY());
            }
        });

        JScrollPane membersScroll = new JScrollPane(membersList);
        membersScroll.setBorder(null);
        membersScroll.getVerticalScrollBar().setUI(new ModernScrollBarUI(4));
        membersScroll.getViewport().setBackground(ThemeColors.BG_PANEL);

        membersPanel.add(membersHeader, BorderLayout.NORTH);
        membersPanel.add(membersScroll, BorderLayout.CENTER);

        // 2. Study Vault Panel
        JPanel vaultPanel = new JPanel(new BorderLayout(0, 6));
        vaultPanel.setBackground(ThemeColors.BG_PANEL);
        vaultPanel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, ThemeColors.BORDER_SUBTLE),
            BorderFactory.createEmptyBorder(10, 14, 10, 14)
        ));

        JLabel vaultHeader = new JLabel("ROOM STUDY VAULT");
        vaultHeader.setFont(ThemeColors.FONT_BOLD);
        vaultHeader.setForeground(ThemeColors.TEXT_MUTED);

        JTextField vaultSearchField = new JTextField();
        vaultSearchField.setFont(ThemeColors.FONT_MUTED);
        vaultSearchField.setBackground(ThemeColors.BG_INPUT);
        vaultSearchField.setForeground(ThemeColors.TEXT_MUTED);
        vaultSearchField.setCaretColor(ThemeColors.TEXT_PRIMARY);
        vaultSearchField.setText("Search files...");
        vaultSearchField.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(ThemeColors.BORDER_SUBTLE, 1),
            BorderFactory.createEmptyBorder(4, 8, 4, 8)
        ));
        vaultSearchField.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusGained(java.awt.event.FocusEvent e) {
                if ("Search files...".equals(vaultSearchField.getText())) {
                    vaultSearchField.setText("");
                    vaultSearchField.setForeground(ThemeColors.TEXT_PRIMARY);
                }
            }
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                if (vaultSearchField.getText().trim().isEmpty()) {
                    vaultSearchField.setText("Search files...");
                    vaultSearchField.setForeground(ThemeColors.TEXT_MUTED);
                }
            }
        });
        vaultSearchField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyReleased(KeyEvent e) {
                String text = vaultSearchField.getText();
                pendingVaultQuery = "Search files...".equals(text) ? "" : text.trim();
                scheduleVaultSearch();
            }
        });

        vaultList.setBackground(ThemeColors.BG_PANEL);
        vaultList.setCellRenderer(new VaultCellRenderer());
        vaultList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() != 2 || !SwingUtilities.isLeftMouseButton(e)) return;
                int idx = vaultList.locationToIndex(e.getPoint());
                if (idx < 0) return;
                SharedFileRecord record = vaultModel.getElementAt(idx);
                if (record != null) downloadAndOpen(record.getRoom(), vaultDownloadKey(record), record.getFilename());
            }
            @Override public void mousePressed(MouseEvent e) { maybeShowVaultMenu(e); }
            @Override public void mouseReleased(MouseEvent e) { maybeShowVaultMenu(e); }
            private void maybeShowVaultMenu(MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int idx = vaultList.locationToIndex(e.getPoint());
                if (idx < 0) return;
                vaultList.setSelectedIndex(idx);
                SharedFileRecord record = vaultModel.getElementAt(idx);
                if (record == null) return;
                String dlKey = vaultDownloadKey(record);
                JPopupMenu menu = new JPopupMenu();
                JMenuItem downloadItem = new JMenuItem("Download");
                downloadItem.addActionListener(ev -> downloadFile(record.getRoom(), dlKey, record.getFilename(), null));
                JMenuItem openItem = new JMenuItem("Download & Open");
                openItem.addActionListener(ev -> downloadAndOpen(record.getRoom(), dlKey, record.getFilename()));
                JMenuItem previewItem = new JMenuItem("Preview");
                previewItem.addActionListener(ev -> previewVaultRecord(record));
                JMenuItem copySha = new JMenuItem("Copy SHA-256");
                copySha.addActionListener(ev -> {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                        new java.awt.datatransfer.StringSelection(record.getSha256()), null);
                    ToastNotification.show(MainHubFrame.this, "Copied", "SHA-256 copied to clipboard.", ToastNotification.Type.INFO);
                });
                menu.add(downloadItem);
                menu.add(openItem);
                menu.add(previewItem);
                menu.add(copySha);
                boolean canDelete = record.getUploader().equalsIgnoreCase(session.username)
                    || ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(session.role);
                if (canDelete) {
                    menu.addSeparator();
                    JMenuItem deleteItem = new JMenuItem("Delete for Everyone");
                    deleteItem.addActionListener(ev -> sendNioFrame(ProtocolConstants.CMD_DELETE_FILE
                        + ProtocolConstants.DELIMITER + record.getRoom()
                        + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(record.getFilename())
                        + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(record.getFileId())));
                    menu.add(deleteItem);
                }
                menu.show(vaultList, e.getX(), e.getY());
            }
        });

        JScrollPane vaultScroll = new JScrollPane(vaultList);
        vaultScroll.setBorder(null);
        vaultScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        vaultScroll.getVerticalScrollBar().setUI(new ModernScrollBarUI(4));
        vaultScroll.getViewport().setBackground(ThemeColors.BG_PANEL);

        JPanel vaultTop = new JPanel(new BorderLayout(0, 6));
        vaultTop.setOpaque(false);
        vaultTop.add(vaultHeader, BorderLayout.NORTH);
        vaultTop.add(vaultSearchField, BorderLayout.SOUTH);

        vaultPanel.add(vaultTop, BorderLayout.NORTH);
        vaultPanel.add(vaultScroll, BorderLayout.CENTER);

        checklistPanel = new ChecklistPanel(
            text -> sendNioFrame(ProtocolConstants.CMD_TASK_ADD + ProtocolConstants.DELIMITER
                + currentRoom + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(text)),
            taskId -> sendNioFrame(ProtocolConstants.CMD_TASK_TOGGLE + ProtocolConstants.DELIMITER
                + currentRoom + ProtocolConstants.DELIMITER + taskId),
            taskId -> sendNioFrame(ProtocolConstants.CMD_TASK_DELETE + ProtocolConstants.DELIMITER
                + currentRoom + ProtocolConstants.DELIMITER + taskId)
        );
        javax.swing.JTabbedPane lowerTabs = new javax.swing.JTabbedPane();
        lowerTabs.setUI(new com.studyhub.ui.theme.WorkspaceTabsUI());
        lowerTabs.setFont(ThemeColors.FONT_BOLD);
        lowerTabs.setBackground(ThemeColors.BG_PANEL);
        lowerTabs.setForeground(ThemeColors.TEXT_PRIMARY);
        lowerTabs.addTab("Vault", vaultPanel);
        lowerTabs.addTab("Checklist", checklistPanel);

        right.add(membersPanel);
        right.add(lowerTabs);

        return right;
    }

    // =========================================================================
    // NETWORKING: NIO SocketChannel Multiplexing + Auto-Reconnect
    // =========================================================================
    private void connectToNioServer() {
        nioConnection.connect();
    }

    private void sendHelloAndJoin() {
        // Send HELLO handshake
        String hello = ProtocolConstants.CMD_HELLO + ProtocolConstants.DELIMITER +
            session.sessionToken + ProtocolConstants.DELIMITER + session.username;
        sendNioFrame(hello);

        if (currentRoom.startsWith("DM:")) {
            sendNioFrame(ProtocolConstants.CMD_DM_HISTORY + ProtocolConstants.DELIMITER + currentRoom.substring(3));
        } else if (!currentRoom.equalsIgnoreCase(ProtocolConstants.DEFAULT_ROOMS[0])) {
            sendNioFrame(ProtocolConstants.CMD_JOIN + ProtocolConstants.DELIMITER + currentRoom);
        }
    }

    private void showReconnectBanner(boolean visible) {
        reconnectBanner.setVisible(visible);
        topBannerHost.revalidate();
        topBannerHost.repaint();
    }

    private void handleInboundNioFrame(String frame) {
        String[] parts = frame.split(ProtocolConstants.DELIMITER_REGEX, -1);
        if (parts.length == 0) return;

        String type = parts[0];
        SwingUtilities.invokeLater(() -> {
            switch (type) {
                case ProtocolConstants.EVT_CHAT: {
                    // CHAT|<room>|<sender>|<encFlag>|<content>|<time>[|<replyRef>]
                    if (parts.length >= 6) {
                        boolean hasReply = parts.length >= 7;
                        String room = parts[1];
                        String sender = parts[2];
                        String encFlag = parts[3];
                        String content = joinRange(parts, 4, hasReply ? parts.length - 2 : parts.length - 1);
                        String time = hasReply ? parts[parts.length - 2] : parts[parts.length - 1];
                        String replyRef = hasReply ? parts[parts.length - 1] : "";

                        String displayContent = content;
                        if (ProtocolConstants.ENC_AES.equalsIgnoreCase(encFlag)) {
                            try {
                                displayContent = CryptoIntegrityService.decryptAes(content, session.aesKeyBase64);
                            } catch (Exception e) {
                                displayContent = "This older encrypted message is unavailable with the current workspace key.";
                            }
                        }

                        onChatArrived(room, sender, displayContent, time,
                            ProtocolConstants.ENC_AES.equalsIgnoreCase(encFlag), replyRef);
                    }
                    break;
                }

                case ProtocolConstants.EVT_USER_LIST: {
                    // USER_LIST|<room>|<user:status>|...
                    if (parts.length >= 2) {
                        String room = parts[1];
                        if (room.equalsIgnoreCase(currentRoom)) {
                            membersModel.clear();
                            for (int i = 2; i < parts.length; i++) {
                                String[] us = parts[i].split(":", -1);
                                String u = us[0];
                                String st = (us.length > 1) ? us[1] : ProtocolConstants.STATUS_ONLINE;
                                String role = us.length > 2 ? us[2] : ProtocolConstants.ROLE_STUDENT;
                                memberRoles.put(u, role);
                                if (us.length > 3) memberNames.put(u, new String(java.util.Base64.getDecoder().decode(us[3]), java.nio.charset.StandardCharsets.UTF_8));
                                membersModel.addElement(new MemberItem(u, st, role, displayNameFor(u)));
                            }
                            // History is replayed before the member list arrives, so cards drawn
                            // earlier still show raw usernames; update them now.
                            for (MessageCard card : messageCards) card.refreshIdentity();
                            for (Component c : chatFeedPanel.getComponents()) if (c instanceof FileShareRow row) row.refreshIdentity();
                        }
                    }
                    break;
                }

                case ProtocolConstants.EVT_PRESENCE_UPDATE:
                    if (parts.length >= 4) {
                        updateMemberStatus(parts[2], parts[3]);
                    }
                    break;

                case ProtocolConstants.EVT_LINK_CARD:
                    // LINK_CARD|<room>|<url>|<ip>|<status>|<title>
                    if (parts.length >= 6) {
                        renderLinkPreviewCard(parts[2], parts[3], parts[4], parts[5]);
                    }
                    break;

                case ProtocolConstants.EVT_FILE_REMOVED: {
                    // FILE_REMOVED|<room>|<escaped filename>|<deletedBy>[|<fileId>]
                    if (parts.length >= 4 && parts[1].equalsIgnoreCase(currentRoom)) {
                        String fileId = parts.length >= 5 ? DataPersistenceManager.decodeField(parts[4]) : "";
                        onFileRemoved(parts[1], DataPersistenceManager.decodeField(parts[2]), parts[3], fileId);
                    }
                    break;
                }

                case ProtocolConstants.EVT_FILE_ADDED: {
                    // FILE_ADDED|<room>|<filename>|<size>|<uploader>|<sha256>[|<storedFilename>|<fileId>]
                    if (parts.length >= 6) {
                        String room = parts[1];
                        String filename = parts[2];
                        long size = Long.parseLong(parts[3]);
                        String uploader = parts[4];
                        String sha256 = parts[5];
                        String storedName = parts.length >= 7 ? DataPersistenceManager.decodeField(parts[6]) : filename;
                        String fileId = parts.length >= 8 ? DataPersistenceManager.decodeField(parts[7]) : ("vault_" + filename);

                        if (room.equalsIgnoreCase(currentRoom)) {
                            SharedFileRecord rec = new SharedFileRecord(fileId, room, filename, storedName, size, sha256, uploader);
                            if (!containsFileRecord(allRoomFiles, rec)) {
                                allRoomFiles.add(rec);
                            }
                            refreshVaultModel();
                            TransferCard own = uploader.equalsIgnoreCase(session.username)
                                ? pendingUploadCards.remove(fileKey(room, filename)) : null;
                            if (own != null) {
                                own.fileId = fileId;
                                own.storedFilename = storedName;
                                own.showFileDetails(uploader, sha256); // one card per file
                            } else {
                                renderFileVaultCard(room, filename, storedName, fileId, size, uploader, sha256, nowTime());
                            }
                        }
                        if (!uploader.equalsIgnoreCase(session.username)) {
                            ToastNotification.show(MainHubFrame.this, "New File Shared",
                                filename + " in " + room + " by " + displayNameFor(uploader), ToastNotification.Type.SUCCESS);
                            Toolkit.getDefaultToolkit().beep();
                        }
                    }
                    break;
                }

                case ProtocolConstants.EVT_ROOM_ACTIVITY: {
                    // ROOM_ACTIVITY|<room>|<sender>
                    if (parts.length >= 3) {
                        String room = parts[1];
                        String sender = parts[2];
                        if (!room.equalsIgnoreCase(currentRoom) && !sender.equalsIgnoreCase(session.username)) {
                            unreadByRoom.merge(room, 1, Integer::sum);
                            refreshRoomsList();
                        }
                    }
                    break;
                }

                case ProtocolConstants.EVT_VAULT_LIST: {
                    // VAULT_LIST|<room>|<fileId>|<original>|<stored>|<size>|<sha>|<uploader>|<timestamp>
                    if (parts.length >= 9) {
                        String room = parts[1];
                        if (room.equalsIgnoreCase(currentRoom)) {
                            String fileId = DataPersistenceManager.decodeField(parts[2]);
                            String original = DataPersistenceManager.decodeField(parts[3]);
                            String stored = DataPersistenceManager.decodeField(parts[4]);
                            long size = Long.parseLong(parts[5]);
                            String sha = DataPersistenceManager.decodeField(parts[6]);
                            String uploader = DataPersistenceManager.decodeField(parts[7]);
                            String ts = DataPersistenceManager.decodeField(parts[8]);

                            SharedFileRecord rec = new SharedFileRecord(fileId, room, original, stored, size, sha, uploader, ts);
                            if (!containsFileRecord(allRoomFiles, rec)) {
                                allRoomFiles.add(rec);
                                refreshVaultModel();
                            }
                        }
                    }
                    break;
                }

                case ProtocolConstants.EVT_HISTORY_BATCH: {
                    // HISTORY_BATCH|<room>|<count>|<entry>|<entry>|...
                    if (parts.length >= 3) {
                        String room = parts[1];
                        int count = Integer.parseInt(parts[2]);
                        if (room.equalsIgnoreCase(currentRoom) && count > 0) {
                            renderSystemNotice("Restored " + count + " previous message(s) from this room");
                            for (int i = 3; i < parts.length; i++) {
                                renderHistoryEntry(DataPersistenceManager.decodeField(parts[i]));
                            }
                        }
                    }
                    break;
                }

                case ProtocolConstants.EVT_ROOM_LIST: {
                    // ROOM_LIST|<room>:<topic>|...
                    List<String> refreshed = new ArrayList<>();
                    for (int i = 1; i < parts.length; i++) {
                        String[] rt = parts[i].split(":", 2);
                        String room = DataPersistenceManager.decodeField(rt[0]);
                        String topic = rt.length > 1 ? DataPersistenceManager.decodeField(rt[1]) : "";
                        if (room.isEmpty()) continue;
                        refreshed.add(room);
                        roomTopics.put(room, topic);
                        if (room.equalsIgnoreCase(currentRoom) && !topic.isEmpty()) {
                            currentRoomTopicLabel.setText(topic);
                        }
                    }
                    if (!refreshed.isEmpty()) {
                        roomList.clear();
                        roomList.addAll(refreshed);
                        refreshRoomsList();
                    }
                    break;
                }

                case ProtocolConstants.EVT_PINNED: {
                    // PINNED|<room>|<payload>
                    if (parts.length >= 2) {
                        String room = parts[1];
                        String payload = parts.length >= 3 ? parts[2] : "";
                        if (room.equalsIgnoreCase(currentRoom)) {
                            showPinnedBanner(payload);
                        }
                    }
                    break;
                }

                case "PROFILE_UPDATED":
                    if (parts.length >= 2) {
                        session.displayName = DataPersistenceManager.decodeField(parts[1]);
                        profileNameLabel.setText(session.displayName);
                        if (profileAvatar != null) profileAvatar.setIdentity(session.username, session.displayName);
                        for (MessageCard card : messageCards) card.refreshIdentity();
                        for (Component c : chatFeedPanel.getComponents()) if (c instanceof FileShareRow row) row.refreshIdentity();
                        ToastNotification.show(this, "Profile updated", "Your display name has been saved.", ToastNotification.Type.SUCCESS);
                    }
                    break;
                case ProtocolConstants.EVT_SYSTEM:
                    if (parts.length >= 2) {
                        renderSystemNotice(parts[1]);
                    }
                    break;

                case ProtocolConstants.EVT_TIMER_SYNC:
                    // TIMER_SYNC|<room>|<state>|<endEpochMs>|<remainingSec>|<label>
                    if (parts.length >= 6 && parts[1].equalsIgnoreCase(currentRoom) && studyTimerBar != null) {
                        long endMs = 0L;
                        int remSec = 0;
                        try { endMs = Long.parseLong(parts[3]); } catch (NumberFormatException ignored) {}
                        try { remSec = Integer.parseInt(parts[4]); } catch (NumberFormatException ignored) {}
                        studyTimerBar.applySync(parts[2], endMs, remSec, DataPersistenceManager.decodeField(parts[5]));
                    }
                    break;

                case ProtocolConstants.EVT_POLL_UPDATE:
                    if (parts.length >= 8 && parts[1].equalsIgnoreCase(currentRoom)) {
                        handlePollUpdate(parts);
                    }
                    break;

                case ProtocolConstants.EVT_TASK_LIST:
                    if (parts.length >= 3 && parts[1].equalsIgnoreCase(currentRoom) && checklistPanel != null) {
                        List<DataPersistenceManager.TaskRecord> list = new ArrayList<>();
                        for (int i = 3; i < parts.length; i++) {
                            DataPersistenceManager.TaskRecord rec = DataPersistenceManager.TaskRecord.fromLine(
                                DataPersistenceManager.decodeField(parts[i]));
                            if (rec != null) list.add(rec);
                        }
                        checklistPanel.updateTasks(list);
                    }
                    break;

                case ProtocolConstants.EVT_WB_STROKE:
                    if (parts.length >= 5 && parts[1].equalsIgnoreCase(currentRoom) && whiteboardDialog != null) {
                        int w = 4;
                        try { w = Integer.parseInt(parts[3]); } catch (NumberFormatException ignored) {}
                        whiteboardDialog.applyRemoteStroke(parts[2], w, parts[4]);
                    }
                    break;

                case ProtocolConstants.EVT_WB_CLEAR:
                    if (parts.length >= 2 && parts[1].equalsIgnoreCase(currentRoom) && whiteboardDialog != null) {
                        whiteboardDialog.clearCanvasLocal();
                    }
                    break;
            }
        });
    }

    private static String joinRange(String[] parts, int from, int to) {
        if (to <= from) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to && i < parts.length; i++) {
            if (i > from) sb.append(ProtocolConstants.DELIMITER);
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    private static boolean containsFileRecord(List<SharedFileRecord> records, SharedFileRecord candidate) {
        for (SharedFileRecord r : records) {
            if (!candidate.getFileId().isEmpty() && candidate.getFileId().equals(r.getFileId())) return true;
        }
        return false;
    }

    private static String vaultDownloadKey(SharedFileRecord record) {
        return (record.getStoredFilename() != null && !record.getStoredFilename().isEmpty())
            ? record.getStoredFilename() : record.getFilename();
    }

    private void openDirectMessageWith(MemberItem item) {
        if (item == null || item.username.equalsIgnoreCase(session.username)) return;
        ensureDmPeer(item.username);
        switchRoom("DM:" + item.username);
    }

    private void ensureDmPeer(String peer) {
        if (peer == null || peer.isBlank() || peer.equalsIgnoreCase(session.username)) return;
        for (String existing : dmPeers) {
            if (existing.equalsIgnoreCase(peer)) return;
        }
        dmPeers.add(peer);
        refreshRoomsList();
    }

    /** Renders one replayed {@code data/history_<room>.log} line into the feed. */
    private void renderHistoryEntry(String line) {
        DataPersistenceManager.HistoryEntry entry = DataPersistenceManager.HistoryEntry.fromLine(line);
        if (entry == null) return;

        if (ProtocolConstants.HIST_MSG.equalsIgnoreCase(entry.getKind())) {
            String text = entry.getPayload();
            if (ProtocolConstants.ENC_AES.equalsIgnoreCase(entry.getEncFlag())) {
                try {
                    text = CryptoIntegrityService.decryptAes(entry.getPayload(), session.aesKeyBase64);
                } catch (Exception e) {
                    text = "This older encrypted message is unavailable with the current workspace key.";
                }
            }
            renderChatMessageCard(entry.getSender(), text, entry.getTimestamp(),
                ProtocolConstants.ENC_AES.equalsIgnoreCase(entry.getEncFlag()), entry.getReplyRef(), true);

        } else if (ProtocolConstants.HIST_LINK.equalsIgnoreCase(entry.getKind())) {
            String[] f = DataPersistenceManager.split(entry.getPayload());
            if (f.length >= 4) {
                renderLinkPreviewCard(
                    DataPersistenceManager.decodeField(f[0]),
                    DataPersistenceManager.decodeField(f[1]),
                    DataPersistenceManager.decodeField(f[2]),
                    DataPersistenceManager.decodeField(f[3]));
            }

        } else if (ProtocolConstants.HIST_FILE.equalsIgnoreCase(entry.getKind())) {
            String[] f = DataPersistenceManager.split(entry.getPayload());
            if (f.length >= 4) {
                String origName = DataPersistenceManager.decodeField(f[0]);
                String storedName = f.length >= 5 ? DataPersistenceManager.decodeField(f[4]) : origName;
                String fileId = f.length >= 6 ? DataPersistenceManager.decodeField(f[5]) : "";
                renderFileVaultCard(currentRoom,
                    origName,
                    storedName,
                    fileId,
                    Long.parseLong(f[1]),
                    DataPersistenceManager.decodeField(f[2]),
                    DataPersistenceManager.decodeField(f[3]),
                    entry.getTimestamp());
            }

        } else if (ProtocolConstants.HIST_FILE_REMOVED.equalsIgnoreCase(entry.getKind())) {
            // History is append-only: a later "removed" entry hides the earlier file card.
            onFileRemoved(currentRoom, DataPersistenceManager.decodeField(entry.getPayload()), entry.getSender(),
                entry.getReplyRef());
        }
    }

    /** Dispatches an incoming chat message: render, badge, mention alert. */
    private void onChatArrived(String room, String sender, String text, String time, boolean isAes, String replyRef) {
        boolean directMessage = room.startsWith("DM:");
        if (directMessage) {
            ensureDmPeer(room.substring(3));
        }
        if (room.equalsIgnoreCase(currentRoom)) {
            renderChatMessageCard(sender, text, time, isAes, replyRef, false);
        } else {
            Integer count = unreadByRoom.get(room);
            unreadByRoom.put(room, (count == null ? 0 : count) + 1);
            refreshRoomsList();
        }

        if (!sender.equalsIgnoreCase(session.username)) {
            if (directMessage) {
                ToastNotification.show(this, "Direct message from " + displayNameFor(sender),
                    stripToLength(text, 120), ToastNotification.Type.INFO);
                Toolkit.getDefaultToolkit().beep();
            } else if (mentionsMe(text)) {
                ToastNotification.show(this, "Mentioned by " + displayNameFor(sender),
                    stripToLength(text, 120), ToastNotification.Type.INFO);
                Toolkit.getDefaultToolkit().beep();
            }
        }
    }

    private boolean mentionsMe(String text) {
        if (text == null || text.isEmpty()) return false;
        String mention = "@" + session.username;
        int idx = text.toLowerCase().indexOf(mention.toLowerCase());
        if (idx < 0) return false;
        int after = idx + mention.length();
        return after >= text.length() || !Character.isLetterOrDigit(text.charAt(after));
    }

    private static String stripToLength(String text, int max) {
        String flat = text.replace("\n", " ");
        return flat.length() <= max ? flat : flat.substring(0, max) + "...";
    }

    private void sendNioFrame(String payload) {
        if (nioConnection != null) {
            nioConnection.sendFrame(payload);
        }
    }

    private void sendMessage() {
        String text = messageInput.getText().trim();
        if (text.isEmpty()) return;

        boolean encrypt = aesEncryptionEnabled;
        String payloadToSend = text;
        String encFlag = ProtocolConstants.ENC_PLAIN;

        if (encrypt) {
            try {
                payloadToSend = CryptoIntegrityService.encryptAes(text, session.aesKeyBase64);
                encFlag = ProtocolConstants.ENC_AES;
            } catch (Exception e) {
                JOptionPane.showMessageDialog(this, "AES Encryption failed: " + e.getMessage(), "Crypto Error", JOptionPane.ERROR_MESSAGE);
                return;
            }
        }

        if (currentRoom.startsWith("DM:")) {
            String peer = currentRoom.substring(3);
            sendNioFrame(ProtocolConstants.CMD_DM + ProtocolConstants.DELIMITER + peer
                + ProtocolConstants.DELIMITER + encFlag + ProtocolConstants.DELIMITER + payloadToSend);
        } else {
            String replyWire = (pendingReply != null) ? pendingReply.toWire() : "";
            String cmd = ProtocolConstants.CMD_MSG + ProtocolConstants.DELIMITER +
                currentRoom + ProtocolConstants.DELIMITER + encFlag + ProtocolConstants.DELIMITER +
                payloadToSend + ProtocolConstants.DELIMITER + replyWire;
            sendNioFrame(cmd);

            if (encrypt) {
                String url = MarkdownFormatter.findFirstUrl(text);
                if (url != null) {
                    sendNioFrame(ProtocolConstants.CMD_LINK_PREVIEW + ProtocolConstants.DELIMITER
                        + currentRoom + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(url));
                }
            }
        }

        messageInput.setText("");
        clearPendingReply();
        emitPresencePulse(currentStatus);
    }

    private void switchRoom(String newRoom) {
        currentRoom = newRoom;
        pendingUploadCards.clear(); // their cards leave the feed with the old room
        boolean isDm = newRoom.startsWith("DM:");
        currentRoomHeaderLabel.setText(isDm ? ("@ " + displayNameFor(newRoom.substring(3))) : newRoom);
        messageInput.repaint(); // refresh the "Message #room" placeholder
        if (isDm) {
            currentRoomTopicLabel.setText("Direct message with " + displayNameFor(newRoom.substring(3)));
        } else {
            String topic = roomTopics.get(newRoom);
            currentRoomTopicLabel.setText((topic == null || topic.isEmpty())
                ? DataPersistenceManager.defaultRoomTopic(newRoom) : topic);
        }

        chatFeedPanel.removeAll();
        if (chatFeedPanel.getComponentCount() == 0) {
            addEmptyRoomState();
        }
        chatFeedPanel.add(chatFiller);
        chatFeedPanel.revalidate();
        chatFeedPanel.repaint();
        messageCards.clear();
        activePollCards.clear();
        lastSender = "";
        vaultModel.clear();
        allRoomFiles.clear();
        if (checklistPanel != null) checklistPanel.updateTasks(List.of());
        if (studyTimerBar != null) studyTimerBar.applySync("IDLE", 0L, 0, "Focus");
        if (whiteboardDialog != null) { whiteboardDialog.dispose(); whiteboardDialog = null; }

        // Entering a room clears its unread badge
        unreadByRoom.remove(newRoom);
        pinnedPayload = "";
        pinnedBanner.setVisible(false);
        refreshRoomsList();
        applyMessageSearch(activeSearchQuery);

        if (isDm) {
            sendNioFrame(ProtocolConstants.CMD_DM_HISTORY + ProtocolConstants.DELIMITER + newRoom.substring(3));
        } else {
            String cmd = ProtocolConstants.CMD_JOIN + ProtocolConstants.DELIMITER + newRoom;
            sendNioFrame(cmd);
            emitPresencePulse(currentStatus);
        }
    }

    // =========================================================================
    // REPLY / QUOTE + MODERATOR PINNING
    // =========================================================================
    private void setPendingReply(String sender, String snippet, String time) {
        pendingReply = new ReplyReference(sender, stripToLength(snippet, 70), time);
        replyLabel.setText("<html>↪ Replying to <b style='color:#5865F2;'>" + escapeHtml(sender)
            + "</b>: " + escapeHtml(pendingReply.snippet) + "</html>");
        replyBanner.setVisible(true);
        replyBanner.revalidate();
        replyBanner.repaint();
        messageInput.requestFocusInWindow();
    }

    private void clearPendingReply() {
        pendingReply = null;
        replyBanner.setVisible(false);
        replyBanner.revalidate();
        replyBanner.repaint();
    }

    private void pinMessage(String sender, String snippet, String time) {
        // Escape the joined record once more so it travels as ONE protocol field; otherwise
        // the server keeps only the first sub-field (the pinner's name) and drops the text.
        String payload = DataPersistenceManager.encodeField(
            DataPersistenceManager.encodeField(session.username)
            + "|" + DataPersistenceManager.encodeField(time)
            + "|" + DataPersistenceManager.encodeField(sender)
            + "|" + DataPersistenceManager.encodeField(stripToLength(snippet, 160)));
        String cmd = ProtocolConstants.CMD_PIN + ProtocolConstants.DELIMITER + currentRoom
            + ProtocolConstants.DELIMITER + payload;
        sendNioFrame(cmd);
    }

    private void clearPinnedMessage() {
        if (!ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(session.role)) {
            ToastNotification.show(this, "Moderators Only",
                "Only moderators can unpin a room message.", ToastNotification.Type.WARNING);
            return;
        }
        String cmd = ProtocolConstants.CMD_PIN + ProtocolConstants.DELIMITER + currentRoom
            + ProtocolConstants.DELIMITER + "";
        sendNioFrame(cmd);
    }

    private void showPinnedBanner(String payload) {
        pinnedPayload = payload == null ? "" : payload;
        if (pinnedPayload.isEmpty()) {
            pinnedBanner.setVisible(false);
            topBannerHost.revalidate();
            topBannerHost.repaint();
            return;
        }
        // Undo the outer escape added in pinMessage(); legacy values pass through unchanged.
        String[] f = DataPersistenceManager.split(DataPersistenceManager.decodeField(pinnedPayload));
        String by = f.length > 0 ? DataPersistenceManager.decodeField(f[0]) : "";
        String time = f.length > 1 ? DataPersistenceManager.decodeField(f[1]) : "";
        String sender = f.length > 2 ? DataPersistenceManager.decodeField(f[2]) : "";
        String text = f.length > 3 ? DataPersistenceManager.decodeField(f[3]) : "";

        pinnedLabel.setText("<html><b style='color:#F2F3F5;'>" + escapeHtml(sender) + "</b> "
            + escapeHtml(text) + " <font color='#949BA4'>— pinned by " + escapeHtml(by)
            + (time.isEmpty() ? "" : " at " + escapeHtml(time)) + "</font></html>");
        pinnedBanner.setVisible(true);
        topBannerHost.revalidate();
        topBannerHost.repaint();
    }

    // =========================================================================
    // CHAT SEARCH (Ctrl+F)
    // =========================================================================
    private void toggleMessageSearch(boolean visible) {
        searchPanel.setVisible(visible);
        if (visible) {
            searchField.requestFocusInWindow();
            searchField.selectAll();
        } else {
            searchField.setText("");
            applyMessageSearch("");
        }
        searchPanel.revalidate();
        searchPanel.repaint();
    }

    private void applyMessageSearch(String query) {
        activeSearchQuery = query == null ? "" : query.trim();
        int hits = 0;
        for (MessageCard card : messageCards) {
            boolean hit = card.applyHighlight(activeSearchQuery);
            if (hit) hits++;
        }
        searchCountLabel.setText(activeSearchQuery.isEmpty() ? "" : hits + " match" + (hits == 1 ? "" : "es"));
        chatFeedPanel.revalidate();
        chatFeedPanel.repaint();
    }

    // =========================================================================
    // VAULT SEARCH (FileSearchCallable on the concurrent engine)
    // =========================================================================
    private void scheduleVaultSearch() {
        if (vaultSearchTimer == null) {
            vaultSearchTimer = new Timer(150, e -> runVaultSearch());
            vaultSearchTimer.setRepeats(false);
        }
        vaultSearchTimer.restart();
    }

    private void runVaultSearch() {
        final String query = pendingVaultQuery;
        final List<SharedFileRecord> snapshot = new ArrayList<>(allRoomFiles);
        final String room = currentRoom;
        final long generation = ++vaultSearchGeneration;
        searchEngine.submit(() -> {
            try {
                final List<SharedFileRecord> matches = new com.studyhub.concurrent.FileSearchCallable(snapshot, query, room).call();
                SwingUtilities.invokeLater(() -> {
                    if ((nioConnection != null && nioConnection.isIntentionalDisconnect())
                        || generation != vaultSearchGeneration || !room.equals(currentRoom)) return;
                    vaultModel.clear();
                    for (SharedFileRecord record : matches) {
                        vaultModel.addElement(record);
                    }
                });
            } catch (Exception ignored) {}
            return null;
        });
    }

    private void refreshVaultModel() {
        pendingVaultQuery = "";
        runVaultSearch();
    }

    // =========================================================================
    // UDP PRESENCE & HEARTBEAT PULSES (Port 9877)
    // =========================================================================
    private void handleComposerTyping() {
        emitPresencePulse(ProtocolConstants.STATUS_TYPING);
        if (typingDebounceTimer != null && typingDebounceTimer.isRunning()) {
            typingDebounceTimer.restart();
        } else {
            typingDebounceTimer = new Timer(2500, e -> emitPresencePulse(currentStatus));
            typingDebounceTimer.setRepeats(false);
            typingDebounceTimer.start();
        }
    }

    private void emitPresencePulse(String status) {
        long seq = pulseSeq.getAndIncrement();
        if (nioConnection == null || nioConnection.isIntentionalDisconnect() || !nioConnection.isConnected()) return;
        if (currentRoom.startsWith("DM:")) return;
        String room = currentRoom;
        try { pulses.execute(() -> PresencePulseService.sendClientPulse(session.host, session.pulsePort, seq, session.username, room, status, session.sessionToken)); }
        catch (java.util.concurrent.RejectedExecutionException ignored) { return; }

        inspectorPanel.logEvent(new PacketLogEvent(
            PacketLogEvent.Module.UDP_BEACON,
            PacketLogEvent.Direction.TX,
            "Sent UDP Pulse #" + seq,
            "User: " + session.username + " | Status: " + status + " | Room: " + currentRoom
        ));
    }

    private void startPresenceHeartbeat() {
        idlePulseTimer = new Timer(NetworkConfig.UDP_PULSE_INTERVAL_MS, e -> emitPresencePulse(currentStatus));
        idlePulseTimer.start();
    }

    private void updateMemberStatus(String user, String status) {
        if (!user.equalsIgnoreCase(session.username)) {
            if (ProtocolConstants.STATUS_TYPING.equalsIgnoreCase(status)) {
                activeTypists.put(user, System.currentTimeMillis() + 3500L);
                ensureTypingSweepTimer();
            } else {
                activeTypists.remove(user);
            }
            refreshTypingIndicator();
        }

        for (int i = 0; i < membersModel.size(); i++) {
            MemberItem m = membersModel.get(i);
            if (m.username.equalsIgnoreCase(user)) {
                membersModel.set(i, new MemberItem(user, status, m.role, m.displayName));
                return;
            }
        }
        membersModel.addElement(new MemberItem(user, status, ProtocolConstants.ROLE_STUDENT));
    }

    private void ensureTypingSweepTimer() {
        if (typingSweepTimer == null) {
            typingSweepTimer = new Timer(1000, e -> refreshTypingIndicator());
        }
        if (!typingSweepTimer.isRunning()) {
            typingSweepTimer.start();
        }
    }

    private void refreshTypingIndicator() {
        long now = System.currentTimeMillis();
        activeTypists.entrySet().removeIf(entry -> entry.getValue() <= now);
        if (activeTypists.isEmpty()) {
            typingIndicatorLabel.setText(" ");
            if (typingSweepTimer != null) typingSweepTimer.stop();
            return;
        }
        List<String> names = new ArrayList<>();
        for (String u : activeTypists.keySet()) {
            names.add(displayNameFor(u));
        }
        if (names.size() == 1) {
            typingIndicatorLabel.setText(names.get(0) + " is typing…");
        } else {
            typingIndicatorLabel.setText(String.join(", ", names) + " are typing…");
        }
    }

    // =========================================================================
    // DRAG & DROP FILE SHARING (Port 9005)
    // =========================================================================
    private void installDropTarget(Component component) {
        new DropTarget(component, new DropTargetAdapter() {
            @Override
            public void dragEnter(java.awt.dnd.DropTargetDragEvent dtde) {
                component.setBackground(ThemeColors.BG_HOVER);
                chatFeedPanel.setBackground(ThemeColors.BG_HOVER);
                chatFeedPanel.repaint();
            }

            @Override
            public void dragExit(java.awt.dnd.DropTargetEvent dte) {
                component.setBackground(ThemeColors.BG_CHAT);
                chatFeedPanel.setBackground(ThemeColors.BG_CHAT);
                chatFeedPanel.repaint();
            }

            @Override
            public void drop(DropTargetDropEvent event) {
                component.setBackground(ThemeColors.BG_CHAT);
                chatFeedPanel.setBackground(ThemeColors.BG_CHAT);
                try {
                    Transferable transferable = event.getTransferable();
                    if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        event.acceptDrop(DnDConstants.ACTION_COPY);
                        @SuppressWarnings("unchecked")
                        List<File> files = (List<File>) transferable.getTransferData(DataFlavor.javaFileListFlavor);
                        event.dropComplete(true);
                        if (files != null && !files.isEmpty()) {
                            uploadFiles(files);
                        }
                    } else {
                        event.rejectDrop();
                    }
                } catch (Exception e) {
                    event.dropComplete(false);
                }
            }
        });
    }

    // =========================================================================
    // TCP FILE VAULT, UPLOADS & DOWNLOADS MANAGER (Port 9005)
    // =========================================================================
    private void chooseAndUploadFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        int res = chooser.showOpenDialog(this);
        if (res == JFileChooser.APPROVE_OPTION) {
            File[] selected = chooser.getSelectedFiles();
            List<File> files = new ArrayList<>();
            for (File f : selected) {
                if (f.isFile()) files.add(f);
            }
            if (!files.isEmpty()) {
                uploadFiles(files);
            }
        }
    }

    /** Uploads one or more files with a live progress card in the chat feed. */
    private void uploadFiles(List<File> files) {
        final String uploadRoom = currentRoom;
        final boolean tamper = simulateTamperEnabled;
        for (File file : files) {
            // The card is built on the EDT (it may arrive from the drag & drop thread).
            final TransferCard[] holder = new TransferCard[1];
            final String key = fileKey(uploadRoom, FileNameUtils.sanitizeName(file.getName()));
            runOnEdt(() -> {
                // Use the same sanitized name the server stores, so later Delete requests match.
                holder[0] = new TransferCard(FileNameUtils.sanitizeName(file.getName()), file.length(), true);
                holder[0].setOwnership(uploadRoom, session.username);
                appendFileRow(session.username, nowTime(), holder[0]);
                // The server also announces our own upload (FILE_ADDED); that announcement
                // updates this card instead of adding a second one for the same file.
                pendingUploadCards.put(key, holder[0]);
            });
            final TransferCard card = holder[0];

            transferManager.submit(() -> {
                FileTransferClient client = new FileTransferClient(session.host, session.filePort,
                    session.sessionToken, inspectorPanel::logEvent);
                FileTransferClient.TransferResult result = client.uploadFile(uploadRoom, file, tamper,
                    (transferred, total) -> {
                        if (card != null) {
                            SwingUtilities.invokeLater(() -> card.setProgress(transferred, total));
                        }
                    });

                SwingUtilities.invokeLater(() -> {
                    if (card == null) return;
                    if (result.success) {
                        uploadedLocalFiles.put(key, file);
                        card.uploadSucceeded(file);
                        ToastNotification.show(MainHubFrame.this, "File Upload Verified",
                            file.getName() + " saved to the server vault.", ToastNotification.Type.SUCCESS);
                    } else if (result.tampered) {
                        pendingUploadCards.remove(key);
                        card.complete("Integrity check failed — file rejected", ThemeColors.STATUS_DANGER);
                        ToastNotification.show(MainHubFrame.this, "TAMPER DETECTED",
                            "Server rejected upload! Computed: " + result.actualSha, ToastNotification.Type.ERROR);
                    } else {
                        pendingUploadCards.remove(key);
                        card.complete("Upload failed: " + result.message, ThemeColors.STATUS_DANGER);
                        ToastNotification.show(MainHubFrame.this, "Upload Failed", result.message, ToastNotification.Type.ERROR);
                    }
                });
            });
        }
    }

    private void downloadFile(String room, String serverIdentifier, String displayFilename, TransferCard card) {
        File dir = FileTransferClient.getUserDownloadDir(session.username);
        File destination = FileNameUtils.uniqueFile(dir, displayFilename);

        transferManager.submit(() -> {
            FileTransferClient client = new FileTransferClient(session.host, session.filePort,
                session.sessionToken, inspectorPanel::logEvent);
            final FileTransferClient.TransferResult result = client.downloadToFile(room, serverIdentifier, destination,
                (transferred, total) -> {
                    if (card != null) {
                        SwingUtilities.invokeLater(() -> card.setProgress(transferred, total));
                    }
                });

            SwingUtilities.invokeLater(() -> {
                if (result.success) {
                    if (card != null) {
                        card.complete("Saved to downloads/" + session.username + "/"
                            + result.savedFile.getName(), ThemeColors.STATUS_ONLINE);
                        card.enableOpenActions(result.savedFile);
                    }
                    ToastNotification.show(MainHubFrame.this, "Download Complete",
                        "Saved to " + result.savedFile.getAbsolutePath(), ToastNotification.Type.SUCCESS);
                } else {
                    if (card != null) {
                        card.complete("Download failed: " + result.message, ThemeColors.STATUS_DANGER);
                        card.actionBtn.setEnabled(true);
                    }
                    ToastNotification.show(MainHubFrame.this, "Download Failed", result.message, ToastNotification.Type.ERROR);
                }
            });
        });
    }

    private void downloadAndOpen(String room, String serverIdentifier, String displayFilename) {
        File dir = FileTransferClient.getUserDownloadDir(session.username);
        File destination = FileNameUtils.uniqueFile(dir, displayFilename);
        transferManager.submit(() -> {
            FileTransferClient client = new FileTransferClient(session.host, session.filePort,
                session.sessionToken, inspectorPanel::logEvent);
            final FileTransferClient.TransferResult result = client.downloadToFile(room, serverIdentifier, destination, null);
            SwingUtilities.invokeLater(() -> {
                if (result.success) {
                    openFile(result.savedFile);
                } else {
                    ToastNotification.show(MainHubFrame.this, "Download Failed", result.message, ToastNotification.Type.ERROR);
                }
            });
        });
    }

    private void openFile(File file) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(file);
            } else {
                ToastNotification.show(this, "Open File", file.getAbsolutePath(), ToastNotification.Type.INFO);
            }
        } catch (Exception e) {
            ToastNotification.show(this, "Open Failed", e.getMessage(), ToastNotification.Type.ERROR);
        }
    }

    private void openDownloadsFolder() {
        try {
            File dir = FileTransferClient.getUserDownloadDir(session.username);
            if (!dir.exists()) dir.mkdirs();
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir);
            } else {
                ToastNotification.show(this, "Downloads Folder", dir.getAbsolutePath(), ToastNotification.Type.INFO);
            }
        } catch (Exception e) {
            ToastNotification.show(this, "Open Failed", e.getMessage(), ToastNotification.Type.ERROR);
        }
    }

    // =========================================================================
    // RICH MESSAGE CARDS & JAVA2D RENDERING
    // =========================================================================

    /**
     * A single chat bubble: avatar + author row + text, with hover actions for
     * Reply / Pin to Room and Ctrl+F hit highlighting.
     */
    private class MessageCard extends JPanel {

        private static final long serialVersionUID = 1L;
        private final String sender;
        private final String text;
        private final String time;
        private final boolean aes;
        private final ReplyReference reply;
        private final JLabel textLabel;
        private final JPanel actionBox;
        /** Child controls that also receive hover events (the Reply / Pin buttons). */
        private JComponent[] hoverTargets = new JComponent[0];
        private boolean hovered;
        /** Name row pieces, refreshed when display names arrive (null for consecutive cards). */
        private JLabel nameLbl;
        private JLabel youLbl;
        private AvatarComponent avatar;
        private JLabel roleTag;
        private Component roleGap;

        MessageCard(String sender, String text, String time, boolean aes, ReplyReference reply, boolean consecutive) {
            this.sender = sender;
            this.text = text;
            this.time = time;
            this.aes = aes;
            this.reply = reply;

            setLayout(new BorderLayout(12, 4));
            setBackground(ThemeColors.BG_CHAT);
            setBorder(BorderFactory.createEmptyBorder(consecutive ? 2 : 8, 8, 2, 8));
            // No fixed height cap (see getMaximumSize): a capped card clipped long messages,
            // which then painted outside their box and flickered on hover.

            JPanel contentBox = new JPanel();
            contentBox.setLayout(new BoxLayout(contentBox, BoxLayout.Y_AXIS));
            contentBox.setOpaque(false);

            if (!consecutive) {
                avatar = new AvatarComponent(sender, 38, null, false);
                add(avatar, BorderLayout.WEST);

                // BoxLayout (not FlowLayout, which adds a leading gap) keeps the name flush with the text.
                JPanel metaRow = new JPanel();
                metaRow.setLayout(new BoxLayout(metaRow, BoxLayout.X_AXIS));
                metaRow.setOpaque(false);
                metaRow.setAlignmentX(Component.LEFT_ALIGNMENT);

                nameLbl = new JLabel();
                nameLbl.setFont(ThemeColors.FONT_BOLD);
                nameLbl.setForeground(sender.equalsIgnoreCase(session.username) ? ThemeColors.ACCENT_PRIMARY : ThemeColors.TEXT_PRIMARY);
                youLbl = new JLabel(" (you)");
                youLbl.setFont(ThemeColors.FONT_MUTED);
                youLbl.setForeground(ThemeColors.TEXT_MUTED);
                youLbl.setVisible(sender.equalsIgnoreCase(session.username));
                refreshIdentity();

                // MOD badge from the sender's real role (was hard-coded to the username "admin").
                roleTag = new JLabel(" MOD ");
                roleTag.setFont(new Font("Dialog", Font.BOLD, 9));
                roleTag.setForeground(ThemeColors.TEXT_DARK);
                roleTag.setOpaque(true);
                roleTag.setBackground(ThemeColors.BADGE_MOD);
                roleGap = Box.createHorizontalStrut(8);

                JLabel timeLbl = new JLabel(time);
                timeLbl.setFont(ThemeColors.FONT_MUTED);
                timeLbl.setForeground(ThemeColors.TEXT_MUTED);

                metaRow.add(nameLbl);
                metaRow.add(youLbl);
                metaRow.add(roleGap);
                metaRow.add(roleTag);
                refreshIdentity();
                metaRow.add(Box.createHorizontalStrut(8));
                metaRow.add(timeLbl);

                if (aes) {
                    JLabel aesPill = new JLabel(new VectorIcon(VectorIcon.Kind.LOCK, 12, ThemeColors.STATUS_ONLINE));
                    aesPill.setToolTipText("Encrypted workspace message");
                    aesPill.setFont(new Font("Dialog", Font.BOLD, 9));
                    aesPill.setForeground(ThemeColors.STATUS_ONLINE);
                    aesPill.setOpaque(true);
                    aesPill.setBackground(ThemeColors.BG_INPUT);
                    metaRow.add(Box.createHorizontalStrut(8));
                    metaRow.add(aesPill);
                }

                // Hover actions (Reply / Pin)
                actionBox = new JPanel();
                actionBox.setLayout(new BoxLayout(actionBox, BoxLayout.X_AXIS));
                actionBox.setOpaque(false);
                actionBox.setVisible(false);

                JButton replyBtn = new JButton("Reply");
                styleHoverAction(replyBtn);
                replyBtn.addActionListener(e -> setPendingReply(sender, text, time));

                JButton pinBtn = new JButton("Pin to Room");
                styleHoverAction(pinBtn);
                pinBtn.addActionListener(e -> pinMessage(sender, text, time));
                // Pinning is moderator-only on the server, so don't offer it to students.
                pinBtn.setVisible(isModerator(session.username));

                JButton copyBtn = new JButton("Copy");
                styleHoverAction(copyBtn);
                copyBtn.addActionListener(e -> {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                        new java.awt.datatransfer.StringSelection(text), null);
                    ToastNotification.show(MainHubFrame.this, "Copied", "Message copied to clipboard.", ToastNotification.Type.INFO);
                });

                actionBox.add(replyBtn);
                actionBox.add(Box.createHorizontalStrut(4));
                actionBox.add(pinBtn);
                actionBox.add(Box.createHorizontalStrut(4));
                actionBox.add(copyBtn);
                metaRow.add(Box.createHorizontalStrut(12));
                metaRow.add(actionBox);
                metaRow.add(Box.createHorizontalGlue());
                // Reserve the row height the hover buttons need, so showing them never makes
                // the message jump down (part of the hover "glitch").
                int rowHeight = Math.max(metaRow.getPreferredSize().height, actionBox.getPreferredSize().height);
                metaRow.setPreferredSize(new Dimension(metaRow.getPreferredSize().width, rowHeight));
                metaRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, rowHeight));
                hoverTargets = new JComponent[] { replyBtn, pinBtn, copyBtn };

                contentBox.add(metaRow);

                if (reply != null) {
                    contentBox.add(Box.createVerticalStrut(2));
                    JLabel quoteLbl = new JLabel("<html><div style='border-left:3px solid #5865F2; padding-left:8px; color:#949BA4;'>"
                        + "<b style='color:#5865F2;'>" + escapeHtml(displayNameFor(reply.sender)) + "</b> "
                        + escapeHtml(reply.snippet) + "</div></html>");
                    quoteLbl.setFont(ThemeColors.FONT_MUTED);
                    quoteLbl.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 4));
                    quoteLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
                    contentBox.add(quoteLbl);
                }
            } else {
                actionBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
                actionBox.setOpaque(false);
                actionBox.setVisible(false);

                JButton replyBtn = new JButton("Reply");
                styleHoverAction(replyBtn);
                replyBtn.addActionListener(e -> setPendingReply(sender, text, time));
                JButton pinBtn = new JButton("Pin to Room");
                styleHoverAction(pinBtn);
                pinBtn.addActionListener(e -> pinMessage(sender, text, time));
                pinBtn.setVisible(isModerator(session.username));
                JButton copyBtn = new JButton("Copy");
                styleHoverAction(copyBtn);
                copyBtn.addActionListener(e -> {
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                        new java.awt.datatransfer.StringSelection(text), null);
                    ToastNotification.show(MainHubFrame.this, "Copied", "Message copied to clipboard.", ToastNotification.Type.INFO);
                });
                actionBox.add(replyBtn);
                actionBox.add(pinBtn);
                actionBox.add(copyBtn);
                hoverTargets = new JComponent[] { replyBtn, pinBtn, copyBtn };

                JPanel indentBox = new JPanel(new BorderLayout());
                indentBox.setOpaque(false);
                indentBox.setBorder(BorderFactory.createEmptyBorder(0, 50, 0, 0));
                textLabel = new JLabel();
                indentBox.add(textLabel, BorderLayout.CENTER);
                indentBox.add(actionBox, BorderLayout.EAST);
                add(indentBox, BorderLayout.CENTER);
                installInteractions();
                applyTooltip();
                renderText("");
                return;
            }

            textLabel = new JLabel();
            // Every row in this column must share LEFT alignment: BoxLayout offsets a left-aligned
            // label toward the middle when siblings are centred, which indented the message text.
            textLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            Component gap = Box.createVerticalStrut(3);
            ((JComponent) gap).setAlignmentX(Component.LEFT_ALIGNMENT);
            contentBox.add(gap);
            contentBox.add(textLabel);
            add(contentBox, BorderLayout.CENTER);

            installInteractions();
            applyTooltip();
            renderText("");
        }

        /** Shows the sender's current display name (and matching avatar initials). */
        void refreshIdentity() {
            if (nameLbl == null) return;
            String display = displayNameFor(sender);
            nameLbl.setText(display);
            if (avatar != null) avatar.setIdentity(sender, display);
            if (roleTag != null) {
                boolean mod = isModerator(sender);
                roleTag.setVisible(mod);
                roleGap.setVisible(mod);
            }
        }

        private void applyTooltip() {
            setToolTipText(sender + " \u2022 " + time
                + (aes ? " \u2022 AES-128 encrypted" : " \u2022 plaintext")
                + (reply != null ? " \u2022 reply to " + reply.sender : ""));
        }

        private void styleHoverAction(JButton button) {
            button.setFont(ThemeColors.FONT_MUTED);
            button.setForeground(ThemeColors.TEXT_MUTED);
            button.setContentAreaFilled(false);
            button.setBorderPainted(false);
            button.setFocusPainted(false);
            button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            // No default button padding: keeps the hover row the same height as the name row.
            button.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
            button.setMargin(new java.awt.Insets(0, 0, 0, 0));
            button.addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { button.setForeground(ThemeColors.TEXT_PRIMARY); }
                @Override public void mouseExited(MouseEvent e) { button.setForeground(ThemeColors.TEXT_MUTED); }
            });
        }

        /**
         * Hover highlight + Reply/Pin buttons. Moving from the card onto one of its buttons fires
         * mouseExited on the card; reacting to that hid the button under the pointer, which then
         * re-entered the card and showed it again - an endless flicker. Only leave the hover
         * state once the pointer is really outside the card.
         */
        private void installInteractions() {
            MouseAdapter hover = new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    setHovered(true);
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    java.awt.Point p = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), MessageCard.this);
                    if (!contains(p)) setHovered(false);
                }
            };
            addMouseListener(hover);
            for (JComponent target : hoverTargets) target.addMouseListener(hover);

            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    maybeShowPopup(e);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    maybeShowPopup(e);
                }
            });
        }

        private void setHovered(boolean value) {
            if (hovered == value) return; // avoid needless relayouts while the mouse moves
            hovered = value;
            actionBox.setVisible(value);
            setBackground(value ? ThemeColors.BG_CARD : ThemeColors.BG_CHAT);
            actionBox.revalidate();
            repaint();
        }

        private void maybeShowPopup(MouseEvent e) {
            if (!e.isPopupTrigger()) return;
            JPopupMenu menu = new JPopupMenu();
            JMenuItem replyItem = new JMenuItem("Reply to " + displayNameFor(sender));
            replyItem.addActionListener(ev -> setPendingReply(sender, text, time));
            JMenuItem copyItem = new JMenuItem("Copy Message");
            copyItem.addActionListener(ev -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                    new java.awt.datatransfer.StringSelection(text), null);
                ToastNotification.show(MainHubFrame.this, "Copied", "Message copied to clipboard.", ToastNotification.Type.INFO);
            });
            JMenuItem pinItem = new JMenuItem("Pin to Room");
            pinItem.addActionListener(ev -> pinMessage(sender, text, time));
            menu.add(replyItem);
            menu.add(copyItem);
            String firstUrl = MarkdownFormatter.findFirstUrl(text);
            if (firstUrl != null) {
                JMenuItem openUrl = new JMenuItem("Open Link");
                openUrl.addActionListener(ev -> {
                    try { Desktop.getDesktop().browse(new URI(firstUrl)); } catch (Exception ignored) {}
                });
                menu.add(openUrl);
            }
            if (isModerator(session.username)) menu.add(pinItem);
            menu.show(e.getComponent(), e.getX(), e.getY());
        }

        private void renderText(String query) {
            int target = messageTextWidth();
            String body = MarkdownFormatter.toHtml(text, query);
            setBodyHtml(target, body);
            // Swing's HTML engine scales CSS px (about x1.3 by default), so a CSS width does not
            // equal on-screen pixels. Measure once and shrink so the text truly fits the target.
            int actual = textLabel.getPreferredSize().width;
            if (actual > target) setBodyHtml(Math.max(120, (int) ((long) target * target / actual) - 2), body);
        }

        private void setBodyHtml(int cssWidth, String body) {
            textLabel.setText("<html><body style='width: " + cssWidth + "px; color: #f2f3f5; font-family: Dialog; font-size: 13px;'>"
                + body + "</body></html>");
        }

        /** Grow to fit the whole message; BoxLayout would otherwise stretch or clip the card. */
        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        /** Applies the Ctrl+F query; returns true when this card contains a hit. */
        boolean applyHighlight(String query) {
            boolean hit = !query.isEmpty() && text != null && text.toLowerCase().contains(query.toLowerCase());
            renderText(query);
            return hit;
        }
    }

    /**
     * On-screen width for message body text: the visible chat width minus the avatar column
     * (~100px from the feed's left edge to the text) and right padding (~24px), plus a safety
     * margin, clamped to a comfortable reading measure.
     */
    private int messageTextWidth() {
        int viewport = chatScrollPane.getViewport().getWidth();
        if (viewport <= 0) return 560; // not laid out yet; corrected on the first resize event
        return Math.max(180, Math.min(760, viewport - 150));
    }

    /** Vertical-only scrolling surface: always as wide as the viewport, never wider. */
    private static final class ScrollableFeed extends JPanel implements javax.swing.Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(java.awt.Rectangle r, int orientation, int direction) { return 24; }
        @Override public int getScrollableBlockIncrement(java.awt.Rectangle r, int orientation, int direction) {
            return Math.max(24, r.height - 48);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() != null && getPreferredSize().height < getParent().getHeight();
        }
    }

    /**
     * Best known display name for a username: our own from the session, others from the latest
     * USER_LIST. Case-insensitive, because usernames are case-insensitive on the server.
     */
    private boolean isModerator(String username) {
        if (username == null) return false;
        if (username.equalsIgnoreCase(session.username)) {
            return ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(session.role);
        }
        for (Map.Entry<String, String> entry : memberRoles.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(username)) {
                return ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(entry.getValue());
            }
        }
        return false;
    }

    private String displayNameFor(String username) {
        if (username == null) return "";
        if (username.equalsIgnoreCase(session.username) && session.displayName != null
                && !session.displayName.isBlank()) {
            return session.displayName;
        }
        for (Map.Entry<String, String> entry : memberNames.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(username) && entry.getValue() != null && !entry.getValue().isBlank()) {
                return entry.getValue();
            }
        }
        return username;
    }

    private void renderChatMessageCard(String sender, String message, String time, boolean isAes,
                                       String replyWire, boolean fromHistory) {
        ReplyReference reply = ReplyReference.fromWire(replyWire);
        // A reply always gets its own header: collapsed ("consecutive") cards have no room for
        // the quoted message, which is why the sender never saw their own reply quote.
        boolean isConsecutive = !fromHistory && reply == null && sender.equalsIgnoreCase(lastSender);
        lastSender = sender;

        MessageCard card = new MessageCard(sender, message, time, isAes, reply, isConsecutive);
        card.applyHighlight(activeSearchQuery);
        messageCards.add(card);
        appendCard(card);
    }

    private void renderLinkPreviewCard(String rawUrl, String hostIp, String status, String title) {
        RoundedPanel card = new RoundedPanel(10, ThemeColors.BG_CARD, ThemeColors.BORDER_SUBTLE, 1);
        card.setLayout(new BorderLayout(10, 4));
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 90));
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createEmptyBorder(4, 50, 4, 16),
            BorderFactory.createEmptyBorder(10, 14, 10, 14)
        ));

        JPanel topRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        topRow.setOpaque(false);

        JLabel badge = new JLabel(" HTTP PREVIEW ");
        badge.setFont(new Font("Dialog", Font.BOLD, 9));
        badge.setForeground(ThemeColors.ACCENT_PRIMARY);
        badge.setOpaque(true);
        badge.setBackground(ThemeColors.BG_INPUT);

        JLabel statusPill = new JLabel(" " + status + " ");
        statusPill.setFont(new Font("Dialog", Font.BOLD, 9));
        statusPill.setForeground(ThemeColors.STATUS_ONLINE);
        statusPill.setOpaque(true);
        statusPill.setBackground(ThemeColors.BG_INPUT);

        JLabel ipLbl = new JLabel("DNS: " + hostIp);
        ipLbl.setFont(ThemeColors.FONT_MUTED);
        ipLbl.setForeground(ThemeColors.TEXT_MUTED);

        topRow.add(badge);
        topRow.add(statusPill);
        topRow.add(ipLbl);

        JLabel titleLbl = new JLabel("<html><b style='color: #5865F2; font-size: 13px;'>" + escapeHtml(title) + "</b></html>");
        JLabel urlLbl = new JLabel("<html><u style='color: #949BA4;'>" + escapeHtml(rawUrl) + "</u></html>");
        urlLbl.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        urlLbl.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                try {
                    Desktop.getDesktop().browse(new URI(rawUrl));
                } catch (Exception ignored) {}
            }
        });

        card.add(topRow, BorderLayout.NORTH);
        card.add(titleLbl, BorderLayout.CENTER);
        card.add(urlLbl, BorderLayout.SOUTH);

        appendCard(card);
    }

    private static String fileKey(String room, String filename) {
        return room.toLowerCase(java.util.Locale.ROOT) + "\n" + filename;
    }

    /**
     * A shared file shown like a chat message: avatar, name, (you) and time on top, the file
     * card underneath. Gives consecutive files the same breathing room as messages and says who
     * shared each one.
     */
    private class FileShareRow extends JPanel {
        private static final long serialVersionUID = 1L;
        final TransferCard card;
        private final String uploader;
        private final JLabel nameLbl = new JLabel();
        private final AvatarComponent avatar;

        FileShareRow(String uploader, String time, TransferCard card) {
            this.card = card;
            this.uploader = uploader;
            setLayout(new BorderLayout(12, 4));
            setBackground(ThemeColors.BG_CHAT);
            setBorder(BorderFactory.createEmptyBorder(8, 8, 6, 8));

            avatar = new AvatarComponent(uploader, 38, null, false);
            JPanel avatarBox = new JPanel(new BorderLayout());
            avatarBox.setOpaque(false);
            avatarBox.add(avatar, BorderLayout.NORTH);
            add(avatarBox, BorderLayout.WEST);

            boolean mine = uploader.equalsIgnoreCase(session.username);
            JPanel metaRow = new JPanel();
            metaRow.setLayout(new BoxLayout(metaRow, BoxLayout.X_AXIS));
            metaRow.setOpaque(false);
            metaRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            nameLbl.setFont(ThemeColors.FONT_BOLD);
            nameLbl.setForeground(mine ? ThemeColors.ACCENT_PRIMARY : ThemeColors.TEXT_PRIMARY);
            metaRow.add(nameLbl);
            if (mine) {
                JLabel you = new JLabel(" (you)");
                you.setFont(ThemeColors.FONT_MUTED);
                you.setForeground(ThemeColors.TEXT_MUTED);
                metaRow.add(you);
            }
            JLabel timeLbl = new JLabel(time == null ? "" : time);
            timeLbl.setFont(ThemeColors.FONT_MUTED);
            timeLbl.setForeground(ThemeColors.TEXT_MUTED);
            metaRow.add(Box.createHorizontalStrut(8));
            metaRow.add(timeLbl);
            metaRow.add(Box.createHorizontalGlue());
            metaRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, metaRow.getPreferredSize().height));

            JPanel content = new JPanel();
            content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
            content.setOpaque(false);
            card.setAlignmentX(Component.LEFT_ALIGNMENT);
            Component gap = Box.createVerticalStrut(6);
            ((JComponent) gap).setAlignmentX(Component.LEFT_ALIGNMENT);
            content.add(metaRow);
            content.add(gap);
            content.add(card);
            add(content, BorderLayout.CENTER);
            refreshIdentity();
        }

        void refreshIdentity() {
            String display = displayNameFor(uploader);
            nameLbl.setText(display);
            avatar.setIdentity(uploader, display);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    private void appendFileRow(String uploader, String time, TransferCard card) {
        appendCard(new FileShareRow(uploader, time, card));
        lastSender = uploader; // a following message from the same person continues under it
    }

    private static String nowTime() {
        return java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
    }

    private void confirmDeleteFile(TransferCard card) {
        int choice = JOptionPane.showConfirmDialog(this,
            "Delete \"" + card.filename + "\" for everyone in " + card.room + "?\n"
                + "It is removed from the room and the vault. This can't be undone.\n"
                + "(Copies people already downloaded stay on their computers.)",
            "Delete file", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) return;
        card.markDeleting();
        sendNioFrame(ProtocolConstants.CMD_DELETE_FILE + ProtocolConstants.DELIMITER + card.room
            + ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(card.filename)
            + (card.fileId != null && !card.fileId.isEmpty()
                ? ProtocolConstants.DELIMITER + DataPersistenceManager.encodeField(card.fileId) : ""));
    }

    /** A file was deleted (live FILE_REMOVED or replayed history): drop its row and vault entry. */
    private void onFileRemoved(String room, String filename, String deletedBy, String fileId) {
        boolean matchById = fileId != null && !fileId.isEmpty();
        for (Component c : chatFeedPanel.getComponents()) {
            if (c instanceof FileShareRow row) {
                boolean matches = matchById && !row.card.fileId.isEmpty()
                    ? fileId.equals(row.card.fileId)
                    : row.card.filename.equalsIgnoreCase(filename);
                if (matches) chatFeedPanel.remove(row);
            }
        }
        allRoomFiles.removeIf(r -> matchById && !r.getFileId().isEmpty()
            ? fileId.equals(r.getFileId())
            : r.getFilename().equalsIgnoreCase(filename));
        refreshVaultModel();
        uploadedLocalFiles.remove(fileKey(room, filename));
        pendingUploadCards.remove(fileKey(room, filename));
        String who = deletedBy.equalsIgnoreCase(session.username) ? "You" : displayNameFor(deletedBy);
        renderSystemNotice(who + " deleted " + filename);
        chatFeedPanel.revalidate();
        chatFeedPanel.repaint();
    }

    private void renderFileVaultCard(String room, String filename, String storedFilename, String fileId,
                                     long size, String uploader, String sha256, String time) {
        TransferCard card = new TransferCard(filename, size, false);
        card.storedFilename = storedFilename != null && !storedFilename.isEmpty() ? storedFilename : filename;
        card.fileId = fileId != null ? fileId : "";
        card.showFileDetails(uploader, sha256);
        String dlKey = !card.fileId.isEmpty() ? card.fileId : card.storedFilename;
        card.enableDownload(() -> downloadFile(room, dlKey, filename, card));

        // Offer "Open" instead of "Download" when we already have the file: the original we
        // uploaded this session, or a copy in this user's downloads folder.
        File original = uploadedLocalFiles.get(fileKey(room, filename));
        File local = new File(FileTransferClient.getUserDownloadDir(session.username), filename);
        if (original != null && original.isFile()) {
            card.enableOpenActions(original);
        } else if (local.exists()) {
            card.enableOpenActions(local);
        }
        card.setOwnership(room, uploader);
        appendFileRow(uploader, time, card);
    }

    private void renderSystemNotice(String text) {
        JPanel notice = new JPanel(new FlowLayout(FlowLayout.CENTER));
        notice.setOpaque(false);
        notice.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
        JLabel l = new JLabel("— " + text + " —");
        l.setFont(ThemeColors.FONT_MUTED);
        l.setForeground(ThemeColors.TEXT_MUTED);
        notice.add(l);
        appendCard(notice);
    }

    /** Runs {@code action} on the Swing event dispatch thread, waiting when called off-EDT. */
    private static void runOnEdt(Runnable action) {
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
            return;
        }
        try {
            SwingUtilities.invokeAndWait(action);
        } catch (Exception e) {
            SwingUtilities.invokeLater(action);
        }
    }

    /** Centered "Welcome to the conversation" placeholder shown while a room has no messages. */
    private void addEmptyRoomState() {
        emptyRoom.setText("<html><div style='text-align:center;'><h2>Welcome to the conversation</h2>"
            + "Drop files here or start the conversation</div></html>");
        emptyRoom.setForeground(ThemeColors.TEXT_MUTED);
        emptyRoom.setHorizontalAlignment(JLabel.CENTER);
        emptyRoom.setAlignmentX(Component.CENTER_ALIGNMENT);
        emptyRoom.setBorder(BorderFactory.createEmptyBorder(56, 20, 28, 20));
        chatFeedPanel.add(emptyRoom);
    }

    /** Adds a card just above the bottom glue so cards keep their natural height. */
    private void appendCard(JComponent card) {
        if (card instanceof MessageCard || card instanceof TransferCard || card instanceof FileShareRow) {
            chatFeedPanel.remove(emptyRoom);
        }
        chatFeedPanel.remove(chatFiller);
        chatFeedPanel.add(card);
        if (chatFeedPanel.getComponentCount() == 0) {
            addEmptyRoomState();
        }
        chatFeedPanel.add(chatFiller);
        chatFeedPanel.revalidate();
        scrollToBottom();
    }

    private void scrollToBottom() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = chatScrollPane.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    private String highlightHtml(String text, String query) {
        String escaped = escapeHtml(text).replace("\n", "<br/>");
        if (query == null || query.isEmpty()) return escaped;
        return escaped.replaceAll("(?i)" + Pattern.quote(escapeHtml(query)),
            "<span style='background-color:#F0B232;color:#111214;'>$0</span>");
    }

    private String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // =========================================================================
    // FILE / TRANSFER CARD WITH LIVE PROGRESS
    // =========================================================================
    private class TransferCard extends RoundedPanel {

        private static final long serialVersionUID = 1L;
        private final JLabel statusLabel = new JLabel(" ");
        private final JProgressBar progressBar = new JProgressBar(0, 100);
        private final JButton actionBtn = new JButton("Download");
        private final JButton openBtn = new JButton("Open File");
        private final JButton deleteBtn = new JButton("Delete");
        private File localFile;
        final String filename;
        String storedFilename = "";
        String fileId = "";
        private String room;
        private String uploader;
        private boolean uploading;
        private boolean deleteWired;

        TransferCard(String filename, long size, boolean upload) {
            super(10, ThemeColors.BG_CARD, ThemeColors.STATUS_ONLINE, 1);
            this.filename = filename;
            this.uploading = upload;
            setLayout(new BorderLayout(12, 0));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 92));
            // Outer spacing now comes from the FileShareRow that holds this card.
            setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));

            JLabel iconLbl = new JLabel(new VectorIcon(VectorIcon.Kind.FILE, 28, ThemeColors.TEXT_MUTED));
            iconLbl.setFont(new Font("Dialog", Font.PLAIN, 28));

            JPanel infoPanel = new JPanel();
            infoPanel.setLayout(new BoxLayout(infoPanel, BoxLayout.Y_AXIS));
            infoPanel.setOpaque(false);

            String sizeStr = formatByteSize(size);
            JLabel nameLbl = new JLabel(filename + " (" + sizeStr + ")");
            nameLbl.setFont(ThemeColors.FONT_HEADER);
            nameLbl.setForeground(ThemeColors.TEXT_PRIMARY);

            statusLabel.setFont(ThemeColors.FONT_MUTED);
            statusLabel.setForeground(ThemeColors.TEXT_MUTED);
            statusLabel.setText(upload ? "Uploading…" : "Shared in this room");

            progressBar.setStringPainted(true);
            progressBar.setFont(ThemeColors.FONT_MUTED);
            progressBar.setForeground(ThemeColors.STATUS_ONLINE);
            progressBar.setBackground(ThemeColors.BG_INPUT);
            progressBar.setPreferredSize(new Dimension(150, 14));
            progressBar.setValue(0);
            progressBar.setVisible(upload);

            infoPanel.add(nameLbl);
            infoPanel.add(Box.createVerticalStrut(2));
            infoPanel.add(statusLabel);
            infoPanel.add(Box.createVerticalStrut(3));
            infoPanel.add(progressBar);

            JPanel buttonBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            buttonBox.setOpaque(false);
            actionBtn.setFont(ThemeColors.FONT_BOLD);
            actionBtn.setForeground(ThemeColors.TEXT_PRIMARY);
            actionBtn.setBackground(ThemeColors.STATUS_ONLINE);
            actionBtn.setBorderPainted(false);
            actionBtn.setFocusPainted(false);
            actionBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            actionBtn.setPreferredSize(new Dimension(100, 30));
            actionBtn.setVisible(!upload);

            openBtn.setFont(ThemeColors.FONT_BOLD);
            openBtn.setForeground(ThemeColors.TEXT_MUTED);
            openBtn.setBackground(ThemeColors.BG_INPUT);
            openBtn.setBorderPainted(false);
            openBtn.setFocusPainted(false);
            openBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            openBtn.setPreferredSize(new Dimension(96, 30));
            openBtn.setVisible(false);

            // Quiet text button; only the uploader or a moderator sees it (see setOwnership).
            deleteBtn.setFont(ThemeColors.FONT_MUTED);
            deleteBtn.setForeground(ThemeColors.TEXT_MUTED);
            deleteBtn.setContentAreaFilled(false);
            deleteBtn.setBorderPainted(false);
            deleteBtn.setFocusPainted(false);
            deleteBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            deleteBtn.setToolTipText("Delete this file for everyone in the room");
            deleteBtn.setVisible(false);
            deleteBtn.addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { deleteBtn.setForeground(ThemeColors.STATUS_DANGER); }
                @Override public void mouseExited(MouseEvent e) { deleteBtn.setForeground(ThemeColors.TEXT_MUTED); }
            });

            buttonBox.add(deleteBtn);
            buttonBox.add(openBtn);
            buttonBox.add(actionBtn);

            add(iconLbl, BorderLayout.WEST);
            add(infoPanel, BorderLayout.CENTER);
            add(buttonBox, BorderLayout.EAST);
        }

        void enableDownload(Runnable action) {
            actionBtn.addActionListener(e -> {
                actionBtn.setEnabled(false);
                progressBar.setVisible(true);
                statusLabel.setText("Downloading…");
                action.run();
            });
        }

        private boolean detailsShown;

        void showFileDetails(String uploader, String sha256) {
            String shortSha = sha256.length() > 16 ? sha256.substring(0, 16) + "…" : sha256;
            String who = uploader.equalsIgnoreCase(session.username) ? "you" : displayNameFor(uploader);
            statusLabel.setText("SHA-256: " + shortSha + " • Uploaded by " + who);
            statusLabel.setForeground(ThemeColors.TEXT_MUTED);
            detailsShown = true;
        }

        /**
         * Which room the file lives in and who shared it. The uploader and moderators get a
         * Delete button (the server enforces the same rule); never while still uploading.
         */
        void setOwnership(String room, String uploader) {
            this.room = room;
            this.uploader = uploader;
            boolean allowed = uploader != null && (uploader.equalsIgnoreCase(session.username)
                || ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(session.role));
            deleteBtn.setVisible(allowed && !uploading);
            if (allowed && !deleteWired) {
                deleteWired = true;
                deleteBtn.addActionListener(e -> confirmDeleteFile(this));
            }
            revalidate();
            repaint();
        }

        void markDeleting() {
            deleteBtn.setEnabled(false);
            statusLabel.setText("Deleting…");
        }

        /** Our own upload finished and was verified: no download needed, just Open the original. */
        void uploadSucceeded(File original) {
            uploading = false;
            if (room != null) setOwnership(room, uploader);
            progressBar.setVisible(false);
            if (!detailsShown) { // FILE_ADDED may already have filled in the hash
                statusLabel.setText("Uploaded by you • SHA-256 verified");
                statusLabel.setForeground(ThemeColors.TEXT_MUTED);
            }
            setBorderColor(ThemeColors.STATUS_ONLINE);
            enableOpenActions(original);
        }

        void setProgress(long transferred, long total) {
            int pct = total <= 0 ? 0 : (int) Math.min(100, (transferred * 100) / total);
            progressBar.setValue(pct);
            progressBar.setString(pct + "%  (" + formatByteSize(transferred) + " / " + formatByteSize(total) + ")");
        }

        private String formatByteSize(long bytes) {
            if (bytes < 1024) return bytes + " B";
            if (bytes < 1024L * 1024L) return String.format("%.1f KB", bytes / 1024.0);
            if (bytes < 1024L * 1024L * 1024L) return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
            return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }

        void complete(String message, Color color) {
            progressBar.setVisible(false);
            statusLabel.setText(message);
            statusLabel.setForeground(color);
            setBorderColor(color);
            revalidate();
            repaint();
        }

        private boolean openWired;

        /** We have the file locally: a single primary "Open" button replaces "Download". */
        void enableOpenActions(File file) {
            this.localFile = file;
            actionBtn.setVisible(false);
            openBtn.setText("Open");
            openBtn.setForeground(ThemeColors.TEXT_PRIMARY);
            openBtn.setBackground(ThemeColors.STATUS_ONLINE);
            openBtn.setToolTipText(file.getAbsolutePath());
            openBtn.setPreferredSize(new Dimension(100, 30));
            openBtn.setVisible(true);
            if (openWired) { revalidate(); repaint(); return; }
            openWired = true;
            openBtn.addActionListener(e -> {
                if (localFile != null) {
                    openFile(localFile);
                }
            });
            revalidate();
            repaint();
        }
    }

    // =========================================================================
    // SWITCH USER / LOG OUT
    // =========================================================================
    private void switchUser() {
        int choice = JOptionPane.showConfirmDialog(this,
            "Log out of '" + session.username + "' and switch to another account?",
            "Switch User / Log Out", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);

        if (choice != JOptionPane.YES_OPTION) {
            return;
        }

        shutdownNetworking();
        dispose();
        StudyHubClientMain.launchSession(inspectorPanel);
    }

    // =========================================================================
    // TLS CERTIFICATE DIALOG
    // =========================================================================
    private void showInviteDialog() {
        JDialog dialog = new JDialog(this, "Invite to " + session.workspaceName, true);
        JPanel body = new JPanel(new BorderLayout(12, 16)); body.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
        body.add(new JLabel("Ask your friend to join this workspace on the same Wi-Fi."), BorderLayout.NORTH);
        JTextField ip = new JTextField(com.studyhub.common.LanAddresses.preferredAddress()); ip.setEditable(false); ip.setFont(ThemeColors.FONT_TITLE);
        body.add(ip, BorderLayout.CENTER);
        PillButton copy = new PillButton("Copy Address");
        copy.addActionListener(e -> { Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(ip.getText()), null); copy.setText("Copied"); });
        body.add(copy, BorderLayout.SOUTH); dialog.setContentPane(body); dialog.pack(); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
    }

    private void showSettingsDialog() {
        JDialog dialog = new JDialog(this, "Workspace Settings", true);
        JPanel body = new JPanel(); body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
        JLabel title = new JLabel("Your profile"); title.setFont(ThemeColors.FONT_TITLE.deriveFont(20f)); body.add(title);
        body.add(Box.createVerticalStrut(16));
        JLabel name = new JLabel("Display name"); body.add(name);
        JTextField display = new JTextField(session.displayName, 30); name.setLabelFor(display); display.setFont(ThemeColors.FONT_BODY);
        display.setBackground(ThemeColors.BG_INPUT); display.setForeground(ThemeColors.TEXT_PRIMARY);
        display.setCaretColor(ThemeColors.TEXT_PRIMARY);
        display.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(ThemeColors.BORDER_SUBTLE), BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        display.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36)); body.add(display);
        body.add(Box.createVerticalStrut(12)); body.add(new JLabel("Study status"));
        JComboBox<String> status = new JComboBox<>(new String[]{"Available", "Focusing / Do Not Disturb", "In Lab"});
        // Explicit dark styling: the inherited defaults rendered light text on a white box.
        // The Windows look-and-feel ignores combo background colours, so use the Basic UI.
        status.setUI(new javax.swing.plaf.basic.BasicComboBoxUI() {
            @Override
            protected JButton createArrowButton() {
                JButton arrow = new javax.swing.plaf.basic.BasicArrowButton(javax.swing.SwingConstants.SOUTH,
                    ThemeColors.BG_INPUT, ThemeColors.BG_INPUT, ThemeColors.TEXT_MUTED, ThemeColors.BG_INPUT);
                arrow.setBorder(BorderFactory.createEmptyBorder());
                return arrow;
            }
        });
        status.setBorder(BorderFactory.createLineBorder(ThemeColors.BORDER_SUBTLE));
        status.setBackground(ThemeColors.BG_INPUT); status.setForeground(ThemeColors.TEXT_PRIMARY);
        status.setFont(ThemeColors.FONT_BODY);
        status.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                list.setBackground(ThemeColors.BG_INPUT);
                setBackground(isSelected && index >= 0 ? ThemeColors.ACCENT_PRIMARY : ThemeColors.BG_INPUT);
                setForeground(ThemeColors.TEXT_PRIMARY);
                setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
                return this;
            }
        });
        for (int i = 0; i < ProtocolConstants.SELECTABLE_STATUSES.length; i++) if (currentStatus.equals(ProtocolConstants.SELECTABLE_STATUSES[i])) status.setSelectedIndex(i);
        status.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36)); body.add(status);
        JLabel error = new JLabel(" "); error.setForeground(ThemeColors.STATUS_DANGER); body.add(error);
        PillButton save = new PillButton("Save Profile");
        save.addActionListener(e -> {
            String value = display.getText().trim();
            if (value.isEmpty() || value.length() > 48) { error.setText("Use a display name with 1–48 characters."); return; }
            if (nioConnection == null || !nioConnection.isConnected()) { error.setText("Reconnect to the workspace before saving."); return; }
            sendNioFrame("UPDATE_PROFILE|" + DataPersistenceManager.encodeField(value));
            currentStatus = ProtocolConstants.SELECTABLE_STATUSES[status.getSelectedIndex()]; emitPresencePulse(currentStatus); dialog.dispose();
        }); body.add(save); body.add(Box.createVerticalStrut(20));
        PillButton downloads = new PillButton("Open Downloads", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 10);
        downloads.setIcon(new VectorIcon(VectorIcon.Kind.FOLDER, 16, ThemeColors.TEXT_MUTED)); downloads.addActionListener(e -> openDownloadsFolder()); body.add(downloads);
        body.add(Box.createVerticalStrut(8));
        PillButton security = new PillButton("Connection Security", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 10);
        security.setIcon(new VectorIcon(VectorIcon.Kind.LOCK, 16, ThemeColors.STATUS_ONLINE)); security.addActionListener(e -> showTlsCertDialog()); body.add(security);
        body.add(Box.createVerticalStrut(8));
        PillButton exportTranscript = new PillButton("Export Room Transcript", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 10);
        exportTranscript.addActionListener(e -> exportRoomTranscript()); body.add(exportTranscript);
        body.add(Box.createVerticalStrut(8));
        PillButton exportVault = new PillButton("Export Vault as ZIP", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 10);
        exportVault.addActionListener(e -> exportVaultAsZip()); body.add(exportVault);
        body.add(Box.createVerticalStrut(8));
        PillButton changePass = new PillButton("Change Password", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 10);
        changePass.addActionListener(e -> showChangePasswordDialog()); body.add(changePass);
        if (session.hosting && StudyHubClientMain.hostedWorkspaceName() != null) {
            body.add(Box.createVerticalStrut(8));
            PillButton stopHost = new PillButton("Stop Hosting Workspace", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.STATUS_DANGER, 10);
            stopHost.addActionListener(e -> {
                int c = JOptionPane.showConfirmDialog(dialog, "Stop hosting this workspace for everyone on your Wi-Fi?",
                    "Stop Hosting", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (c == JOptionPane.YES_OPTION) {
                    StudyHubClientMain.stopHostedWorkspace();
                    session.hosting = false;
                    dialog.dispose();
                    ToastNotification.show(this, "Hosting Stopped", "The embedded workspace host has been stopped.", ToastNotification.Type.INFO);
                }
            });
            body.add(stopHost);
        }
        body.add(Box.createVerticalStrut(16));
        javax.swing.JCheckBox diagnostics = new javax.swing.JCheckBox("Developer Diagnostics", inspectorExpanded);
        diagnostics.addActionListener(e -> setDiagnostics(diagnostics.isSelected())); body.add(diagnostics);
        body.add(Box.createVerticalStrut(16));
        PillButton logout = new PillButton("Log Out / Switch Workspace", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.STATUS_DANGER, 10);
        logout.addActionListener(e -> { dialog.dispose(); switchUser(); }); body.add(logout);
        for (Component child : body.getComponents()) if (child instanceof JComponent component) component.setAlignmentX(0);
        dialog.setContentPane(body); dialog.getRootPane().setDefaultButton(save); dialog.pack(); dialog.setLocationRelativeTo(this); dialog.setVisible(true);
    }

    private void promptCreatePoll() {
        if (currentRoom.startsWith("DM:")) return;
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JTextField qField = new JTextField(24);
        JTextField optsField = new JTextField("Option A, Option B, Option C", 24);
        JTextField correctField = new JTextField(6);
        p.add(new JLabel("Question:"));
        p.add(qField);
        p.add(Box.createVerticalStrut(6));
        p.add(new JLabel("Options (comma-separated, 2–8):"));
        p.add(optsField);
        p.add(Box.createVerticalStrut(6));
        p.add(new JLabel("Quiz Mode correct option # (1-based, optional):"));
        p.add(correctField);
        if (JOptionPane.showConfirmDialog(this, p, "Create Live Poll / Quiz",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        String question = qField.getText().trim();
        String[] rawOpts = optsField.getText().split(",");
        List<String> opts = new ArrayList<>();
        for (String o : rawOpts) {
            if (!o.trim().isEmpty()) opts.add(o.trim());
        }
        if (question.isEmpty() || opts.size() < 2) {
            ToastNotification.show(this, "Invalid poll", "Enter a question and at least 2 options.", ToastNotification.Type.WARNING);
            return;
        }
        int correctIdx = -1;
        String corr = correctField.getText().trim();
        if (!corr.isEmpty()) {
            try {
                int parsed = Integer.parseInt(corr) - 1;
                if (parsed >= 0 && parsed < opts.size()) correctIdx = parsed;
            } catch (NumberFormatException ignored) {}
        }
        StringBuilder cmd = new StringBuilder(ProtocolConstants.CMD_POLL_CREATE)
            .append(ProtocolConstants.DELIMITER).append(currentRoom)
            .append(ProtocolConstants.DELIMITER).append(DataPersistenceManager.encodeField(question))
            .append(ProtocolConstants.DELIMITER).append(correctIdx);
        for (String o : opts) {
            cmd.append(ProtocolConstants.DELIMITER).append(DataPersistenceManager.encodeField(o));
        }
        sendNioFrame(cmd.toString());
    }

    private void handlePollUpdate(String[] parts) {
        String room = parts[1];
        String pollId = parts[2];
        String creator = DataPersistenceManager.decodeField(parts[3]);
        String question = DataPersistenceManager.decodeField(parts[4]);
        int correctIdx = -1;
        int optCount = 0;
        try { correctIdx = Integer.parseInt(parts[5]); } catch (NumberFormatException ignored) {}
        try { optCount = Integer.parseInt(parts[6]); } catch (NumberFormatException ignored) {}
        List<String> options = new ArrayList<>();
        List<Integer> votes = new ArrayList<>();
        for (int i = 0; i < optCount && (7 + i) < parts.length; i++) {
            String item = parts[7 + i];
            int sep = item.lastIndexOf(':');
            if (sep >= 0) {
                options.add(DataPersistenceManager.decodeField(item.substring(0, sep)));
                int v = 0;
                try { v = Integer.parseInt(item.substring(sep + 1)); } catch (NumberFormatException ignored) {}
                votes.add(v);
            }
        }
        int myVote = -1;
        if (7 + optCount < parts.length) {
            try { myVote = Integer.parseInt(parts[7 + optCount]); } catch (NumberFormatException ignored) {}
        }
        PollCard existing = activePollCards.get(pollId);
        if (existing != null) {
            existing.update(creator, question, correctIdx, options, votes, myVote);
        } else {
            PollCard card = new PollCard(pollId, creator, question, correctIdx, options, votes, myVote,
                idx -> sendNioFrame(ProtocolConstants.CMD_POLL_VOTE + ProtocolConstants.DELIMITER
                    + room + ProtocolConstants.DELIMITER + pollId + ProtocolConstants.DELIMITER + idx));
            activePollCards.put(pollId, card);
            chatFeedPanel.remove(emptyRoom);
            appendCard(card);
        }
    }

    private void openWhiteboard() {
        if (currentRoom.startsWith("DM:")) return;
        if (whiteboardDialog == null) {
            whiteboardDialog = new WhiteboardDialog(this, currentRoom, new WhiteboardDialog.StrokeListener() {
                @Override public void onStroke(String colorHex, int width, String points) {
                    sendNioFrame(ProtocolConstants.CMD_WB_STROKE + ProtocolConstants.DELIMITER
                        + currentRoom + ProtocolConstants.DELIMITER + colorHex + ProtocolConstants.DELIMITER
                        + width + ProtocolConstants.DELIMITER + points);
                }
                @Override public void onClear() {
                    sendNioFrame(ProtocolConstants.CMD_WB_CLEAR + ProtocolConstants.DELIMITER + currentRoom);
                }
            });
            sendNioFrame(ProtocolConstants.CMD_WB_SYNC + ProtocolConstants.DELIMITER + currentRoom);
        }
        whiteboardDialog.setVisible(true);
        whiteboardDialog.toFront();
    }

    private void previewVaultRecord(SharedFileRecord record) {
        File local = new File(FileTransferClient.getUserDownloadDir(session.username), record.getFilename());
        File uploaded = uploadedLocalFiles.get(fileKey(record.getRoom(), record.getFilename()));
        File existing = uploaded != null && uploaded.isFile() ? uploaded : (local.isFile() ? local : null);
        if (existing != null) {
            if (FilePreviewDialog.supports(existing)) FilePreviewDialog.showPreview(this, existing);
            else openFile(existing);
            return;
        }
        transferManager.submit(() -> {
            FileTransferClient client = new FileTransferClient(session.host, session.filePort,
                session.sessionToken, inspectorPanel::logEvent);
            FileTransferClient.TransferResult res = client.downloadToFile(record.getRoom(), vaultDownloadKey(record), local, null);
            SwingUtilities.invokeLater(() -> {
                if (res.success && res.savedFile != null) {
                    if (FilePreviewDialog.supports(res.savedFile)) FilePreviewDialog.showPreview(this, res.savedFile);
                    else openFile(res.savedFile);
                } else {
                    ToastNotification.show(this, "Preview Failed", res.message, ToastNotification.Type.ERROR);
                }
            });
        });
    }

    private void exportRoomTranscript() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File(currentRoom.replace("#", "").replace(":", "_") + "-transcript.md"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File target = chooser.getSelectedFile();
        boolean html = target.getName().toLowerCase().endsWith(".html");
        StringBuilder sb = new StringBuilder();
        if (html) {
            sb.append("<!doctype html><html><meta charset='utf-8'><title>").append(escapeHtml(currentRoom))
                .append("</title><body style='font-family:sans-serif;max-width:800px;margin:24px auto;'>")
                .append("<h1>").append(escapeHtml(currentRoom)).append("</h1>");
            for (MessageCard c : messageCards) {
                sb.append("<p><b>").append(escapeHtml(displayNameFor(c.sender))).append("</b> ")
                    .append("<small>").append(escapeHtml(c.time)).append("</small><br>")
                    .append(escapeHtml(c.text).replace("\n", "<br>")).append("</p>");
            }
            sb.append("</body></html>");
        } else {
            sb.append("# ").append(currentRoom).append("\n\n");
            for (MessageCard c : messageCards) {
                sb.append("**").append(displayNameFor(c.sender)).append("** `").append(c.time).append("`\n")
                    .append(c.text).append("\n\n");
            }
        }
        try {
            java.nio.file.Files.writeString(target.toPath(), sb.toString(), java.nio.charset.StandardCharsets.UTF_8);
            ToastNotification.show(this, "Transcript Exported", target.getName(), ToastNotification.Type.SUCCESS);
        } catch (Exception e) {
            ToastNotification.show(this, "Export Failed", e.getMessage(), ToastNotification.Type.ERROR);
        }
    }

    private void exportVaultAsZip() {
        if (allRoomFiles.isEmpty()) {
            ToastNotification.show(this, "Vault Empty", "No files in " + currentRoom + " to export.", ToastNotification.Type.INFO);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File(currentRoom.replace("#", "").replace(":", "_") + "-vault.zip"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File zipTarget = chooser.getSelectedFile();
        List<SharedFileRecord> snapshot = new ArrayList<>(allRoomFiles);
        transferManager.submit(() -> {
            File tmpDir = FileTransferClient.getUserDownloadDir(session.username);
            FileTransferClient client = new FileTransferClient(session.host, session.filePort,
                session.sessionToken, inspectorPanel::logEvent);
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                    new java.io.FileOutputStream(zipTarget))) {
                int added = 0;
                for (SharedFileRecord rec : snapshot) {
                    File local = new File(tmpDir, rec.getFilename());
                    File source = local.isFile() ? local : null;
                    if (source == null) {
                        File dl = FileNameUtils.uniqueFile(tmpDir, rec.getFilename());
                        FileTransferClient.TransferResult r = client.downloadToFile(rec.getRoom(), vaultDownloadKey(rec), dl, null);
                        if (r.success) source = r.savedFile;
                    }
                    if (source != null && source.isFile()) {
                        zos.putNextEntry(new java.util.zip.ZipEntry(added + "_" + rec.getFilename()));
                        java.nio.file.Files.copy(source.toPath(), zos);
                        zos.closeEntry();
                        added++;
                    }
                }
                final int count = added;
                SwingUtilities.invokeLater(() -> ToastNotification.show(this, "Vault Exported",
                    "Bundled " + count + " file(s) into " + zipTarget.getName(), ToastNotification.Type.SUCCESS));
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> ToastNotification.show(this, "ZIP Export Failed",
                    e.getMessage(), ToastNotification.Type.ERROR));
            }
        });
    }

    private void showChangePasswordDialog() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        javax.swing.JPasswordField oldField = new javax.swing.JPasswordField(18);
        javax.swing.JPasswordField newField = new javax.swing.JPasswordField(18);
        javax.swing.JPasswordField confField = new javax.swing.JPasswordField(18);
        p.add(new JLabel("Current password:")); p.add(oldField);
        p.add(Box.createVerticalStrut(6));
        p.add(new JLabel("New password (min 6 chars):")); p.add(newField);
        p.add(Box.createVerticalStrut(6));
        p.add(new JLabel("Confirm new password:")); p.add(confField);
        if (JOptionPane.showConfirmDialog(this, p, "Change Password",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        String oldPw = new String(oldField.getPassword());
        String newPw = new String(newField.getPassword());
        String confPw = new String(confField.getPassword());
        if (newPw.length() < 6 || !newPw.equals(confPw)) {
            ToastNotification.show(this, "Invalid password", "New passwords must match and be at least 6 characters.", ToastNotification.Type.WARNING);
            return;
        }
        new Thread(() -> {
            TlsAuthClient client = new TlsAuthClient(session.host, session.tlsPort, inspectorPanel::logEvent);
            TlsAuthClient.RegisterResult res = client.changePassword(session.username, oldPw, newPw);
            SwingUtilities.invokeLater(() -> {
                if (res.success) {
                    session.passwordSha256 = CryptoIntegrityService.computeSha256(newPw);
                    ToastNotification.show(this, "Password Updated", "Your password was changed securely over TLS.", ToastNotification.Type.SUCCESS);
                } else {
                    ToastNotification.show(this, "Password Change Failed", res.errorMessage, ToastNotification.Type.ERROR);
                }
            });
        }, "Change-Password").start();
    }

    private void showTlsCertDialog() {
        TlsAuthClient.CertificateDetails cert = session.certificateDetails;
        if (cert == null) return;

        JDialog dialog = new JDialog(this, "Connection & Certificate Info", true);
        dialog.setSize(720, 460);
        dialog.setLocationRelativeTo(this);
        dialog.getContentPane().setBackground(ThemeColors.BG_PANEL);
        dialog.setLayout(new BorderLayout());

        JPanel p = new JPanel(new GridLayout(9, 1, 6, 6));
        p.setBackground(ThemeColors.BG_PANEL);
        p.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));

        p.add(createCertField("Workspace address:", session.host));
        p.add(createCertField("Trust:", "TOFU · saved certificate pin · compare with host on first connection"));
        p.add(createCertField("Message encryption:", "Shared workspace AES key (host-managed, not end-to-end)"));
        p.add(createCertField("Negotiated Protocol:", cert.protocol));
        p.add(createCertField("Cipher Suite:", cert.cipherSuite));
        p.add(createCertField("Subject DN:", cert.subjectDN));
        p.add(createCertField("Issuer DN:", cert.issuerDN));
        p.add(createCertField("Valid Until:", cert.validTo));
        p.add(createCertField("SHA-256 Fingerprint:", cert.sha256Fingerprint));

        PillButton closeBtn = new PillButton("Close", ThemeColors.ACCENT_PRIMARY, ThemeColors.ACCENT_HOVER, ThemeColors.TEXT_PRIMARY, 14);
        closeBtn.addActionListener(e -> dialog.dispose());

        JPanel btnBar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 14, 10));
        btnBar.setOpaque(false);
        btnBar.add(closeBtn);

        dialog.add(p, BorderLayout.CENTER);
        dialog.add(btnBar, BorderLayout.SOUTH);
        dialog.setVisible(true);
    }

    private JPanel createCertField(String label, String val) {
        JPanel f = new JPanel(new BorderLayout(8, 0));
        f.setOpaque(false);
        JLabel l = new JLabel(label);
        l.setFont(ThemeColors.FONT_BOLD);
        l.setForeground(ThemeColors.TEXT_MUTED);

        JTextField v = new JTextField(val); v.setEditable(false); v.setBorder(null);
        v.setBackground(ThemeColors.BG_PANEL); v.setToolTipText(val);
        v.setFont(ThemeColors.FONT_MONO);
        v.setForeground(ThemeColors.TEXT_PRIMARY);

        f.add(l, BorderLayout.WEST);
        f.add(v, BorderLayout.CENTER);
        return f;
    }

    // =========================================================================
    // CUSTOM RENDERERS FOR SIDEBARS
    // =========================================================================
    private class MemberCellRenderer extends JPanel implements ListCellRenderer<MemberItem> {

        private static final long serialVersionUID = 1L;
        private final AvatarComponent avatar = new AvatarComponent("?", 28);
        private final JLabel nameLbl = new JLabel();
        private final JLabel roleLbl = new JLabel();
        private final JLabel statusLbl = new JLabel();

        public MemberCellRenderer() {
            setLayout(new BorderLayout(8, 0));
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));

            nameLbl.setFont(ThemeColors.FONT_HEADER);
            roleLbl.setFont(new Font("Dialog", Font.BOLD, 9));
            statusLbl.setFont(ThemeColors.FONT_MUTED);

            JPanel textP = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            textP.setOpaque(false);
            textP.add(nameLbl);
            textP.add(roleLbl);

            JPanel south = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            south.setOpaque(false);
            south.add(statusLbl);

            JPanel center = new JPanel(new BorderLayout());
            center.setOpaque(false);
            center.add(textP, BorderLayout.NORTH);
            center.add(south, BorderLayout.SOUTH);

            add(avatar, BorderLayout.WEST);
            add(center, BorderLayout.CENTER);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends MemberItem> list, MemberItem item, int index, boolean isSelected, boolean cellHasFocus) {
            setBackground(isSelected ? ThemeColors.BG_HOVER : ThemeColors.BG_PANEL);
            avatar.setIdentity(item.username, item.displayName);
            boolean self = item.username.equalsIgnoreCase(session.username);
            // Plain text for others; for ourselves add a muted "(you)" tag.
            nameLbl.setText(self
                ? "<html>" + escapeHtml(item.displayName) + " <span style='color:#949BA4; font-weight:normal;'>(you)</span></html>"
                : item.displayName);
            nameLbl.setForeground(ThemeColors.TEXT_PRIMARY);

            Color dotColor;
            if (ProtocolConstants.STATUS_TYPING.equalsIgnoreCase(item.status)) {
                dotColor = ThemeColors.STATUS_TYPING;
            } else if (ProtocolConstants.STATUS_FOCUS.equalsIgnoreCase(item.status)
                || ProtocolConstants.STATUS_LAB.equalsIgnoreCase(item.status)) {
                dotColor = ThemeColors.BADGE_MOD;
            } else {
                dotColor = ThemeColors.STATUS_ONLINE;
            }
            avatar.setStatusColor(dotColor);

            boolean customStatus = ProtocolConstants.STATUS_FOCUS.equalsIgnoreCase(item.status)
                || ProtocolConstants.STATUS_LAB.equalsIgnoreCase(item.status)
                || ProtocolConstants.STATUS_AVAILABLE.equalsIgnoreCase(item.status)
                || ProtocolConstants.STATUS_IDLE.equalsIgnoreCase(item.status);
            statusLbl.setText(customStatus ? ProtocolConstants.describeStatus(item.status) : "");
            statusLbl.setForeground(ThemeColors.TEXT_MUTED);

            if (ProtocolConstants.ROLE_MODERATOR.equalsIgnoreCase(item.role)) {
                roleLbl.setText("MOD");
                roleLbl.setForeground(ThemeColors.BADGE_MOD);
            } else {
                roleLbl.setText("");
            }

            return this;
        }
    }

    private class VaultCellRenderer extends JPanel implements ListCellRenderer<SharedFileRecord> {

        private static final long serialVersionUID = 1L;
        private final JLabel nameLbl = new JLabel();
        private final JLabel metaLbl = new JLabel();

        public VaultCellRenderer() {
            setLayout(new BorderLayout(0, 2));
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

            nameLbl.setFont(ThemeColors.FONT_HEADER);
            nameLbl.setForeground(ThemeColors.TEXT_PRIMARY);

            metaLbl.setFont(ThemeColors.FONT_MUTED);
            metaLbl.setForeground(ThemeColors.TEXT_MUTED);

            add(nameLbl, BorderLayout.NORTH);
            add(metaLbl, BorderLayout.SOUTH);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends SharedFileRecord> list, SharedFileRecord record, int index, boolean isSelected, boolean cellHasFocus) {
            setBackground(isSelected ? ThemeColors.BG_HOVER : ThemeColors.BG_PANEL);
            nameLbl.setText(record.getFilename());
            nameLbl.setIcon(new VectorIcon(VectorIcon.Kind.FILE, 16, ThemeColors.TEXT_MUTED));
            metaLbl.setText(record.getFormattedSize() + " • " + record.getUploader() + " • " + record.getTimestamp());
            String ext = record.getExtension();
            setToolTipText("Click to download • Double-click to download and open"
                + (ext.isEmpty() ? "" : " • Type: ." + ext));
            return this;
        }
    }
}
