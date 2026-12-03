package com.studyhub.test;

import com.studyhub.ui.*;
import com.studyhub.ui.theme.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.lang.reflect.*;
import java.nio.file.*;
import javax.imageio.ImageIO;
import javax.swing.*;

/** Java SE-only Swing rendering and interaction checks; run with a graphical desktop. */
public final class UiSmokeTest {
    private static MainHubFrame workspace;
    private static NetworkInspectorPanel inspector;
    private static final Path OUTPUT = Path.of("build", "ui-review");
    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUTPUT);
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); ThemeColors.installDefaults();
                    NetworkInspectorPanel panel = new NetworkInspectorPanel();
                    LoginDiscoveryDialog welcome = new LoginDiscoveryDialog(null, panel);
                    welcome.setModal(false); welcome.setVisible(true);
                    require(((JTextField)field(welcome, "username")).getText().isEmpty(), "Sign-in does not advertise or prefill evaluation accounts");
                    require(((JTabbedPane)field(welcome, "workspaceModes")).getSelectedIndex() == 0, "Join workspace is the default");
                    snapshot(welcome, "01-welcome");
                    ((AbstractButton)field(welcome, "create")).doClick();
                    snapshot(welcome, "02-create-account");
                    ((JTabbedPane)field(welcome, "workspaceModes")).setSelectedIndex(1);
                    snapshot(welcome, "03-host-workspace");
                    ((JTextField)field(welcome, "workspaceName")).setText("CS Networking Study Group");
                    require("CS Networking Study Group".equals(call(welcome, "validatedWorkspaceName")), "Workspace names accept ordinary words");
                    ((JTabbedPane)field(welcome, "workspaceModes")).setSelectedIndex(0);
                    AbstractButton manual = button(welcome, "Connect with IP Address"); manual.doClick();
                    ((JTextField)field(welcome, "address")).setText("192.168.1.42");
                    require("192.168.1.42".equals(call(welcome, "joinAddress")), "Manual LAN address passes validation");
                    welcome.setSize(940, 650); welcome.validate();
                    ((JComponent)field(welcome, "primary")).scrollRectToVisible(new Rectangle(0, 0, 100, 36));
                    snapshot(welcome, "07-compact-onboarding");
                    JComponent submit = (JComponent)field(welcome, "primary");
                    require(!submit.getVisibleRect().isEmpty(), "Submit action remains reachable on a short laptop screen");
                    welcome.dispose();
                    LoginDiscoveryDialog.SessionData session = new LoginDiscoveryDialog.SessionData();
                    session.host = "192.0.2.1"; session.nioPort = 9000; session.pulsePort = 9877;
                    session.tlsPort = 9443; session.filePort = com.studyhub.common.NetworkConfig.FILE_TRANSFER_PORT; session.username = "alex"; session.displayName = "Alex Morgan";
                    session.role = "STUDENT"; session.workspaceName = "CS Networking"; session.hosting = true;
                    session.sessionToken = "ui-rendering"; session.certificateDetails = new com.studyhub.security.TlsAuthClient.CertificateDetails();
                    inspector = new NetworkInspectorPanel(); workspace = new MainHubFrame(session, inspector); workspace.setVisible(true);
                    require(!inspector.isVisible(), "Diagnostics are hidden by default");
                    require(button(workspace, "Settings") != null && button(workspace, "Invite to workspace") != null, "Settings and invite actions available");
                    require(button(workspace, "Inspector") == null, "No diagnostics button in main chrome");
                    snapshot(workspace, "04-workspace");
                    Object action = workspace.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                        .get(KeyStroke.getKeyStroke(KeyEvent.VK_I, KeyEvent.CTRL_DOWN_MASK | KeyEvent.SHIFT_DOWN_MASK));
                    require(action != null, "Ctrl+Shift+I is registered");
                    workspace.getRootPane().getActionMap().get(action).actionPerformed(new ActionEvent(workspace, 0, "diagnostics"));
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            verifyRoomHistoryReplay();
            verifyLongMessageLayout();
            verifyMessageCardHoverAndAlignment();
            verifyOwnRepliesAndNames();
            verifySingleFileCard();
            Thread.sleep(500);
            SwingUtilities.invokeAndWait(() -> {
                try {
                    require(inspector.isVisible(), "Shortcut opens diagnostics");
                    JTabbedPane tabs = find(inspector, JTabbedPane.class); require(tabs != null && tabs.getTabCount() == 5, "All five networking tabs preserved");
                    tabs.setSelectedIndex(2);
                    AbstractButton tamper = button(inspector, "Simulate MITM File Tampering"); require(tamper != null, "Tamper simulation lives in TLS & Crypto");
                    tamper.doClick(); require((Boolean)field(workspace, "simulateTamperEnabled"), "Evaluation toggle reaches file upload state");
                    snapshot(workspace, "05-developer-diagnostics");
                    workspace.getRootPane().getActionMap().get("diagnostics").actionPerformed(new ActionEvent(workspace, 0, "diagnostics"));
                    require(!(Boolean)field(workspace, "simulateTamperEnabled"), "Closing diagnostics disables tamper simulation");
                    Timer close = new Timer(250, e -> {
                        for (Window window : Window.getWindows()) if (window instanceof JDialog dialog && dialog.isVisible()) {
                            try { snapshot(dialog, "06-settings"); } catch (Exception ex) { throw new RuntimeException(ex); }
                            dialog.dispose();
                        }
                    }); close.setRepeats(false); close.start();
                    button(workspace, "Settings").doClick();
                    call(workspace, "shutdownNetworking"); workspace.dispose();
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            System.out.println("Swing smoke checks passed. Rendered previews: " + OUTPUT.toAbsolutePath());
            System.exit(0);
        } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
    }
    private static void verifyRoomHistoryReplay() throws Exception {
        String key = com.studyhub.security.CryptoIntegrityService.generateAesKeyBase64();
        String plain = "Saved notes | C:\\notes\\week1 and literal \\p";
        String secret = "Encrypted study notes";
        String encrypted = com.studyhub.security.CryptoIntegrityService.encryptAes(secret, key);
        com.studyhub.common.DataPersistenceManager.HistoryEntry first = new com.studyhub.common.DataPersistenceManager.HistoryEntry(
            "MSG", "12:00", "alex", "STUDENT", "PLAIN", plain, "");
        com.studyhub.common.DataPersistenceManager.HistoryEntry second = new com.studyhub.common.DataPersistenceManager.HistoryEntry(
            "MSG", "12:01", "sam", "STUDENT", "AES", encrypted, "alex|quoted note|12:00");
        String replay = "HISTORY_BATCH|#general|2|" + com.studyhub.common.DataPersistenceManager.encodeField(first.toLine())
            + "|" + com.studyhub.common.DataPersistenceManager.encodeField(second.toLine());
        SwingUtilities.invokeAndWait(() -> {
            try {
                ((LoginDiscoveryDialog.SessionData)field(workspace, "session")).aesKeyBase64 = key;
                invokeString(workspace, "handleInboundNioFrame", replay);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        SwingUtilities.invokeAndWait(() -> {
            try {
                verifyRenderedMessages(plain, secret);
                invokeString(workspace, "switchRoom", "#exam-prep");
                require(((java.util.List<?>)field(workspace, "messageCards")).isEmpty(), "Switching rooms clears the previous room feed");
                invokeString(workspace, "switchRoom", "#general");
                invokeString(workspace, "handleInboundNioFrame", replay);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        SwingUtilities.invokeAndWait(() -> {
            try { verifyRenderedMessages(plain, secret); snapshot(workspace, "08-restored-room-history"); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }
    /** A very long message must wrap inside the chat area: no sideways scrolling, no clipping. */
    private static void verifyLongMessageLayout() throws Exception {
        String longText = "Long wrapped message ".repeat(400);
        com.studyhub.common.DataPersistenceManager.HistoryEntry entry = new com.studyhub.common.DataPersistenceManager.HistoryEntry(
            "MSG", "12:02", "alex", "STUDENT", "PLAIN", longText, "");
        String replay = "HISTORY_BATCH|#general|1|" + com.studyhub.common.DataPersistenceManager.encodeField(entry.toLine());
        SwingUtilities.invokeAndWait(() -> {
            try { invokeString(workspace, "handleInboundNioFrame", replay); } catch (Exception e) { throw new RuntimeException(e); }
        });
        SwingUtilities.invokeAndWait(() -> {
            try {
                workspace.validate();
                JScrollPane scroll = (JScrollPane) field(workspace, "chatScrollPane");
                require(scroll.getHorizontalScrollBarPolicy() == JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
                    "Chat feed never scrolls sideways");
                java.util.List<?> cards = (java.util.List<?>) field(workspace, "messageCards");
                JComponent card = (JComponent) cards.get(cards.size() - 1);
                JComponent label = (JComponent) field(card, "textLabel");
                int viewportWidth = scroll.getViewport().getWidth();
                Point labelRight = SwingUtilities.convertPoint(label, label.getWidth(), 0, scroll.getViewport());
                // The label must be given at least the width its wrapped HTML needs; otherwise the
                // text is clipped on the right even though the box itself fits.
                require(card.getWidth() <= viewportWidth && labelRight.x <= viewportWidth
                        && label.getWidth() >= label.getPreferredSize().width,
                    "Long message wraps within the visible chat width");
                require(card.getHeight() >= card.getPreferredSize().height && card.getHeight() > 420,
                    "Long message card grows to fit its text instead of clipping");
                snapshot(workspace, "09-long-message");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /** Text sits flush under the name, hover is stable over the buttons, and the empty state is centred. */
    private static void verifyMessageCardHoverAndAlignment() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                workspace.validate();
                java.util.List<?> cards = (java.util.List<?>) field(workspace, "messageCards");
                JComponent card = (JComponent) cards.get(0);
                JComponent label = (JComponent) field(card, "textLabel");
                Container column = label.getParent();
                Component metaRow = column.getComponent(0);
                int textX = SwingUtilities.convertPoint(label, 0, 0, card).x;
                int nameX = SwingUtilities.convertPoint(column, metaRow.getX(), 0, card).x;
                require(Math.abs(textX - nameX) <= 1, "Message text starts flush under the sender name (no indent)");

                int before = card.getHeight();
                Method hover = card.getClass().getDeclaredMethod("setHovered", boolean.class);
                hover.setAccessible(true);
                hover.invoke(card, true);
                workspace.validate();
                require(card.getHeight() == before, "Showing Reply / Pin on hover does not change the message height");

                // Pointer moves from the card onto the Reply button: the card gets mouseExited at a
                // point that is still inside it. That must NOT end the hover (it caused the flicker).
                long now = System.currentTimeMillis();
                card.dispatchEvent(new MouseEvent(card, MouseEvent.MOUSE_EXITED, now, 0, 20, 10, 0, false));
                require(Boolean.TRUE.equals(field(card, "hovered")), "Hover stays on while the pointer is over Reply / Pin");
                card.dispatchEvent(new MouseEvent(card, MouseEvent.MOUSE_EXITED, now, 0, -5, -5, 0, false));
                require(Boolean.FALSE.equals(field(card, "hovered")), "Hover ends when the pointer leaves the message");

                invokeString(workspace, "switchRoom", "#algorithms");
                workspace.validate();
                JComponent empty = (JComponent) field(workspace, "emptyRoom");
                JComponent feed = (JComponent) field(workspace, "chatFeedPanel");
                int emptyCentre = empty.getX() + empty.getWidth() / 2;
                require(Math.abs(emptyCentre - feed.getWidth() / 2) <= 4, "Empty-room welcome is horizontally centred");
                snapshot(workspace, "10-empty-room-centred");
                invokeString(workspace, "switchRoom", "#general");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /** The sender sees their own reply quote, their messages say "(you)", and names come from USER_LIST. */
    private static void verifyOwnRepliesAndNames() throws Exception {
        // Inbound frames are handled with invokeLater, so send in one EDT turn and check in the next.
        String[] me = new String[2];
        onEdt(() -> {
            LoginDiscoveryDialog.SessionData session = (LoginDiscoveryDialog.SessionData) field(workspace, "session");
            me[0] = session.username; me[1] = session.displayName;
            String replyWire = com.studyhub.common.DataPersistenceManager.encodeField(
                com.studyhub.common.DataPersistenceManager.encodeField("sam") + "|"
                + com.studyhub.common.DataPersistenceManager.encodeField("quoted text") + "|"
                + com.studyhub.common.DataPersistenceManager.encodeField("12:01"));
            invokeString(workspace, "handleInboundNioFrame", "CHAT|#general|" + me[0] + "|PLAIN|first of mine|12:03|");
            invokeString(workspace, "handleInboundNioFrame", "CHAT|#general|" + me[0] + "|PLAIN|my reply|12:04|" + replyWire);
        });
        onEdt(() -> {
            java.util.List<?> cards = (java.util.List<?>) field(workspace, "messageCards");
            Object replyCard = cards.get(cards.size() - 1);
            require(field(replyCard, "reply") != null && field(replyCard, "nameLbl") != null,
                "Own reply right after own message keeps its header and quoted message");
            require(me[1].equals(((JLabel) field(replyCard, "nameLbl")).getText())
                    && ((JLabel) field(replyCard, "youLbl")).isVisible(),
                "Own messages show the display name with a (you) tag");
            invokeString(workspace, "handleInboundNioFrame", "CHAT|#general|sam|PLAIN|hello there|12:05|");
        });
        onEdt(() -> {
            String b64 = java.util.Base64.getEncoder().encodeToString("Sam Lee".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            invokeString(workspace, "handleInboundNioFrame", "USER_LIST|#general|SAM:ONLINE:MODERATOR:" + b64);
        });
        onEdt(() -> {
            java.util.List<?> cards = (java.util.List<?>) field(workspace, "messageCards");
            Object samCard = cards.get(cards.size() - 1);
            require("Sam Lee".equals(((JLabel) field(samCard, "nameLbl")).getText())
                    && !((JLabel) field(samCard, "youLbl")).isVisible(),
                "Existing messages update to the member's display name when USER_LIST arrives");
            require(((JLabel) field(samCard, "roleTag")).isVisible(),
                "MOD badge follows the member's real role from USER_LIST");
            Object myCard = cards.get(cards.size() - 2);
            require(!((JLabel) field(myCard, "roleTag")).isVisible(), "Students get no MOD badge");
            JComponent[] actions = (JComponent[]) field(myCard, "hoverTargets");
            require(actions[0].isVisible() && !actions[1].isVisible(),
                "Students see Reply but not Pin (pinning is moderator-only)");
            workspace.validate();
            snapshot(workspace, "11-own-reply-and-names");
        });
    }

    /**
     * Own upload = one row with "Open" + "Delete"; someone else's file = one row with "Download"
     * and no "Delete"; a FILE_REMOVED event removes the row and leaves a notice.
     */
    private static void verifySingleFileCard() throws Exception {
        java.io.File original = java.io.File.createTempFile("studyhub_ui_upload_", ".pdf");
        original.deleteOnExit();
        String name = original.getName();
        String sha = "10b4bae9f380ad86aa00000000000000000000000000000000000000000000ff";
        Object[] cardHolder = new Object[1];
        String[] me = new String[1];
        onEdt(() -> {
            me[0] = ((LoginDiscoveryDialog.SessionData) field(workspace, "session")).username;
            // Simulate uploadFiles(): an upload row registered as pending, then a verified result.
            Class<?> cardClass = Class.forName("com.studyhub.ui.MainHubFrame$TransferCard");
            java.lang.reflect.Constructor<?> ctor = cardClass.getDeclaredConstructor(MainHubFrame.class, String.class, long.class, boolean.class);
            ctor.setAccessible(true);
            Object card = ctor.newInstance(workspace, name, 1_300_000L, true);
            cardHolder[0] = card;
            Method own = cardClass.getDeclaredMethod("setOwnership", String.class, String.class);
            own.setAccessible(true);
            own.invoke(card, "#general", me[0]);
            require(!((JButton) field(card, "deleteBtn")).isVisible(), "No Delete while the upload is still running");
            Method appendRow = MainHubFrame.class.getDeclaredMethod("appendFileRow", String.class, String.class, cardClass);
            appendRow.setAccessible(true);
            appendRow.invoke(workspace, me[0], "12:06:00", card);
            Method key = MainHubFrame.class.getDeclaredMethod("fileKey", String.class, String.class);
            key.setAccessible(true);
            String fileKey = (String) key.invoke(null, "#general", name);
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> pending = (java.util.Map<String, Object>) field(workspace, "pendingUploadCards");
            pending.put(fileKey, card);
            @SuppressWarnings("unchecked")
            java.util.Map<String, java.io.File> uploaded = (java.util.Map<String, java.io.File>) field(workspace, "uploadedLocalFiles");
            uploaded.put(fileKey, original);
            Method done = cardClass.getDeclaredMethod("uploadSucceeded", java.io.File.class);
            done.setAccessible(true);
            done.invoke(card, original);
            // The server's announcement of our own upload arrives afterwards.
            invokeString(workspace, "handleInboundNioFrame", "FILE_ADDED|#general|" + name + "|1300000|" + me[0] + "|" + sha);
        });
        onEdt(() -> {
            Object card = cardHolder[0];
            require(fileRows().size() == 1, "Own upload shows ONE file row (got " + fileRows().size() + ")");
            require(((JButton) field(card, "openBtn")).isVisible() && !((JButton) field(card, "actionBtn")).isVisible(),
                "Uploader gets Open, not Download");
            require(((JLabel) field(card, "statusLabel")).getText().contains("Uploaded by you"),
                "Own upload says \"Uploaded by you\"");
            require(((JButton) field(card, "deleteBtn")).isVisible(), "Uploader can delete their own file");
            invokeString(workspace, "handleInboundNioFrame", "FILE_ADDED|#general|notes-from-sam.pdf|2048|sam|" + sha);
        });
        onEdt(() -> {
            java.util.List<Component> rows = fileRows();
            Object other = field(rows.get(rows.size() - 1), "card");
            require(rows.size() == 2 && ((JButton) field(other, "actionBtn")).isVisible()
                    && !((JButton) field(other, "openBtn")).isVisible(),
                "Someone else's file shows one row with Download");
            require(!((JButton) field(other, "deleteBtn")).isVisible(), "Students cannot delete other people's files");
            workspace.validate();
            Component first = rows.get(0), second = rows.get(1);
            require(second.getY() - (first.getY() + first.getHeight()) >= 0 && first.getHeight() > ((JComponent) field(first, "card")).getHeight(),
                "File rows have a name/time header and do not overlap");
            workspace.validate();
            snapshot(workspace, "12-file-cards");
            invokeString(workspace, "handleInboundNioFrame", "FILE_REMOVED|#general|" + name + "|" + me[0]);
        });
        onEdt(() -> {
            java.util.List<Component> rows = fileRows();
            require(rows.size() == 1 && "notes-from-sam.pdf".equals(field(field(rows.get(0), "card"), "filename")),
                "FILE_REMOVED removes the deleted file's row");
            boolean notice = java.util.Arrays.stream(((JComponent) field(workspace, "chatFeedPanel")).getComponents())
                .filter(c -> c instanceof JPanel).flatMap(c -> java.util.Arrays.stream(((JPanel) c).getComponents()))
                .anyMatch(c -> c instanceof JLabel l && l.getText().contains("You deleted " + name));
            require(notice, "A notice says who deleted the file");
        });
        // The vault list is refreshed by a background search task; give it a moment.
        boolean vaultUpdated = false;
        for (int i = 0; i < 30 && !vaultUpdated; i++) {
            Thread.sleep(100);
            boolean[] gone = new boolean[1];
            onEdt(() -> {
                javax.swing.DefaultListModel<?> vault = (javax.swing.DefaultListModel<?>) field(workspace, "vaultModel");
                gone[0] = vault.size() > 0 && java.util.Collections.list(vault.elements()).stream()
                    .noneMatch(r -> r.toString().contains(name) || name.equals(readFilename(r)));
            });
            vaultUpdated = gone[0];
        }
        require(vaultUpdated, "Deleted file disappears from the Room Study Vault");
        onEdt(() -> { workspace.validate(); snapshot(workspace, "13-file-deleted"); });
    }

    private static String readFilename(Object record) {
        try { return (String) record.getClass().getMethod("getFilename").invoke(record); }
        catch (Exception e) { return ""; }
    }

    private static java.util.List<Component> fileRows() throws Exception {
        return java.util.Arrays.stream(((JComponent) field(workspace, "chatFeedPanel")).getComponents())
            .filter(c -> c.getClass().getSimpleName().equals("FileShareRow")).toList();
    }

    private interface EdtStep { void run() throws Exception; }
    private static void onEdt(EdtStep step) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try { step.run(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void verifyRenderedMessages(String plain, String secret) throws Exception {
        java.util.List<?> cards = (java.util.List<?>)field(workspace, "messageCards");
        require(cards.size() == 2 && plain.equals(field(cards.get(0), "text")) && secret.equals(field(cards.get(1), "text")),
            "Saved plain and encrypted messages render after returning to the room");
    }
    private static void invokeString(Object obj, String name, String argument) throws Exception {
        Method method = obj.getClass().getDeclaredMethod(name, String.class); method.setAccessible(true); method.invoke(obj, argument);
    }

    private static void snapshot(Window window, String name) throws Exception {
        window.validate();
        BufferedImage image = new BufferedImage(window.getWidth(), window.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics(); window.paintAll(g); g.dispose(); ImageIO.write(image, "png", OUTPUT.resolve(name + ".png").toFile());
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); System.out.println("  ✓ " + message); }
    private static Object field(Object obj, String name) throws Exception { Field f = obj.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(obj); }
    private static Object call(Object obj, String name) throws Exception { Method m = obj.getClass().getDeclaredMethod(name); m.setAccessible(true); return m.invoke(obj); }
    private static AbstractButton button(Container parent, String text) {
        for (Component c : parent.getComponents()) {
            if (c instanceof AbstractButton b && text.equals(b.getText())) return b;
            if (c instanceof Container child) { AbstractButton b = button(child, text); if (b != null) return b; }
        } return null;
    }
    private static <T> T find(Container parent, Class<T> type) {
        for (Component c : parent.getComponents()) {
            if (type.isInstance(c)) return type.cast(c);
            if (c instanceof Container child) { T result = find(child, type); if (result != null) return result; }
        } return null;
    }
}
