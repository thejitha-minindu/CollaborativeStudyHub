package com.studyhub.ui;

import com.studyhub.ui.theme.ModernScrollBarUI;
import com.studyhub.ui.theme.PillButton;
import com.studyhub.ui.theme.ThemeColors;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

/**
 * Pure-Swing inline preview modal for images (png/jpg/gif/bmp) and text/code files (capped at 512 KB).
 */
public final class FilePreviewDialog extends JDialog {

    private static final long serialVersionUID = 1L;
    private static final int MAX_TEXT_BYTES = 512 * 1024;
    private static final Set<String> IMAGE_EXTS = Set.of("png", "jpg", "jpeg", "gif", "bmp");
    private static final Set<String> TEXT_EXTS = Set.of(
        "txt", "md", "java", "py", "js", "ts", "json", "xml", "html", "css", "csv", "log",
        "c", "cpp", "h", "sh", "bat", "sql", "yaml", "yml", "properties", "ini", "toml"
    );

    public static boolean supports(File file) {
        if (file == null || !file.isFile()) return false;
        String ext = extension(file.getName());
        return IMAGE_EXTS.contains(ext) || TEXT_EXTS.contains(ext);
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return (dot >= 0 && dot < name.length() - 1) ? name.substring(dot + 1).toLowerCase() : "";
    }

    public static void showPreview(JFrame owner, File file) {
        FilePreviewDialog dialog = new FilePreviewDialog(owner, file);
        dialog.setVisible(true);
    }

    private FilePreviewDialog(JFrame owner, File file) {
        super(owner, "Preview — " + file.getName(), true);
        setSize(820, 600);
        setLocationRelativeTo(owner);
        getContentPane().setBackground(ThemeColors.BG_PANEL);
        setLayout(new BorderLayout(0, 8));

        String ext = extension(file.getName());
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        footer.setOpaque(false);

        if (IMAGE_EXTS.contains(ext)) {
            try {
                BufferedImage img = ImageIO.read(file);
                if (img == null) throw new IllegalStateException("Unsupported image encoding");
                int maxW = 760, maxH = 490;
                double scale = Math.min(1.0, Math.min((double) maxW / img.getWidth(), (double) maxH / img.getHeight()));
                Image display = scale < 1.0
                    ? img.getScaledInstance((int) (img.getWidth() * scale), (int) (img.getHeight() * scale), Image.SCALE_SMOOTH)
                    : img;
                JLabel pic = new JLabel(new ImageIcon(display));
                pic.setHorizontalAlignment(JLabel.CENTER);
                JScrollPane scroll = new JScrollPane(pic);
                scroll.setBorder(null);
                scroll.getViewport().setBackground(ThemeColors.BG_CARD);
                add(scroll, BorderLayout.CENTER);
                footer.add(new JLabel(img.getWidth() + " × " + img.getHeight() + " px"));
            } catch (Exception e) {
                add(new JLabel("Could not preview image: " + e.getMessage(), JLabel.CENTER), BorderLayout.CENTER);
            }
        } else {
            try {
                byte[] raw = Files.readAllBytes(file.toPath());
                boolean truncated = raw.length > MAX_TEXT_BYTES;
                String content = new String(raw, 0, Math.min(raw.length, MAX_TEXT_BYTES), StandardCharsets.UTF_8);
                JTextArea area = new JTextArea(content);
                area.setEditable(false);
                area.setBackground(ThemeColors.BG_CARD);
                area.setForeground(ThemeColors.TEXT_PRIMARY);
                area.setCaretColor(ThemeColors.TEXT_PRIMARY);
                area.setFont(ThemeColors.FONT_MONO);
                area.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

                JScrollPane scroll = new JScrollPane(area);
                scroll.setBorder(BorderFactory.createLineBorder(ThemeColors.BORDER_SUBTLE));
                scroll.getVerticalScrollBar().setUI(new ModernScrollBarUI(6));
                add(scroll, BorderLayout.CENTER);

                if (truncated) {
                    JLabel note = new JLabel("Showing first 512 KB of file");
                    note.setForeground(ThemeColors.TEXT_MUTED);
                    footer.add(note);
                }
                PillButton copyBtn = new PillButton("Copy All", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 10);
                copyBtn.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                    new StringSelection(area.getText()), null));
                footer.add(copyBtn);
            } catch (Exception e) {
                add(new JLabel("Could not preview file: " + e.getMessage(), JLabel.CENTER), BorderLayout.CENTER);
            }
        }

        PillButton close = new PillButton("Close");
        close.setPreferredSize(new Dimension(90, 30));
        close.addActionListener(e -> dispose());
        footer.add(close);
        add(footer, BorderLayout.SOUTH);
    }
}
