package com.studyhub.ui;

import com.studyhub.ui.theme.PillButton;
import com.studyhub.ui.theme.ThemeColors;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

/**
 * Collaborative room whiteboard built with pure Java2D ({@link BufferedImage} + {@link Graphics2D}).
 * Strokes are broadcast over NIO so everyone in the room can sketch topologies and diagrams together.
 */
public class WhiteboardDialog extends JDialog {

    private static final long serialVersionUID = 1L;
    private static final int CANVAS_W = 860;
    private static final int CANVAS_H = 480;

    public interface StrokeListener {
        void onStroke(String colorHex, int width, String points);
        void onClear();
    }

    private final BufferedImage canvas = new BufferedImage(CANVAS_W, CANVAS_H, BufferedImage.TYPE_INT_RGB);
    private final JPanel surface;
    private final StrokeListener listener;
    private Color activeColor = new Color(0xF2, 0xF3, 0xF5);
    private int brushWidth = 3;

    public WhiteboardDialog(JFrame owner, String roomName, StrokeListener listener) {
        super(owner, "Collaborative Whiteboard — " + roomName, false);
        this.listener = listener;
        setSize(900, 560);
        setLocationRelativeTo(owner);
        getContentPane().setBackground(ThemeColors.BG_PANEL);
        setLayout(new BorderLayout(0, 6));

        clearCanvasLocal();

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        toolbar.setBackground(ThemeColors.BG_RAIL);
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, ThemeColors.BORDER_SUBTLE));

        Color[] palette = {
            new Color(0xF2, 0xF3, 0xF5),
            new Color(0x58, 0x65, 0xF2),
            new Color(0x23, 0xA5, 0x5A),
            new Color(0xF0, 0xB2, 0x32),
            new Color(0xF2, 0x3F, 0x43)
        };
        String[] names = {"White", "Blue", "Green", "Amber", "Red"};
        for (int i = 0; i < palette.length; i++) {
            final Color c = palette[i];
            PillButton swatch = new PillButton(names[i], c, c.darker(), i == 0 || i == 3 ? ThemeColors.TEXT_DARK : Color.WHITE, 8);
            swatch.setFont(ThemeColors.FONT_MUTED);
            swatch.setPreferredSize(new Dimension(62, 26));
            swatch.addActionListener(e -> activeColor = c);
            toolbar.add(swatch);
        }

        PillButton eraser = new PillButton("Eraser", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 8);
        eraser.setFont(ThemeColors.FONT_MUTED);
        eraser.addActionListener(e -> activeColor = ThemeColors.BG_CARD);
        toolbar.add(eraser);

        JComboBox<Integer> sizes = new JComboBox<>(new Integer[]{2, 4, 7, 12});
        sizes.setSelectedItem(4);
        brushWidth = 4;
        sizes.addActionListener(e -> brushWidth = (Integer) sizes.getSelectedItem());
        toolbar.add(sizes);

        PillButton clearBtn = new PillButton("Clear Room", ThemeColors.STATUS_DANGER, ThemeColors.STATUS_DANGER.darker(), Color.WHITE, 8);
        clearBtn.setFont(ThemeColors.FONT_MUTED);
        clearBtn.addActionListener(e -> {
            clearCanvasLocal();
            if (this.listener != null) this.listener.onClear();
        });
        toolbar.add(clearBtn);

        PillButton saveBtn = new PillButton("Save PNG", ThemeColors.BG_INPUT, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 8);
        saveBtn.setFont(ThemeColors.FONT_MUTED);
        saveBtn.addActionListener(e -> exportPng());
        toolbar.add(saveBtn);

        surface = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                g.drawImage(canvas, 0, 0, null);
            }
        };
        surface.setPreferredSize(new Dimension(CANVAS_W, CANVAS_H));
        surface.setBackground(ThemeColors.BG_CARD);

        List<Point> currentStroke = new ArrayList<>();
        MouseAdapter draw = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                currentStroke.clear();
                currentStroke.add(e.getPoint());
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                Point prev = currentStroke.isEmpty() ? e.getPoint() : currentStroke.get(currentStroke.size() - 1);
                Point next = e.getPoint();
                currentStroke.add(next);
                paintSegment(prev, next, activeColor, brushWidth);
                surface.repaint();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (currentStroke.size() >= 2 && WhiteboardDialog.this.listener != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < currentStroke.size(); i++) {
                        if (i > 0) sb.append(';');
                        Point p = currentStroke.get(i);
                        sb.append(p.x).append(',').append(p.y);
                    }
                    String hex = String.format("#%02x%02x%02x", activeColor.getRed(), activeColor.getGreen(), activeColor.getBlue());
                    WhiteboardDialog.this.listener.onStroke(hex, brushWidth, sb.toString());
                }
                currentStroke.clear();
            }
        };
        surface.addMouseListener(draw);
        surface.addMouseMotionListener(draw);

        add(toolbar, BorderLayout.NORTH);
        add(surface, BorderLayout.CENTER);
    }

    public void applyRemoteStroke(String colorHex, int width, String points) {
        Color color;
        try { color = Color.decode(colorHex); } catch (Exception e) { color = ThemeColors.TEXT_PRIMARY; }
        String[] pairs = points.split(";");
        Point prev = null;
        for (String pair : pairs) {
            String[] xy = pair.split(",");
            if (xy.length != 2) continue;
            try {
                Point pt = new Point(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]));
                if (prev != null) paintSegment(prev, pt, color, width);
                prev = pt;
            } catch (NumberFormatException ignored) {}
        }
        surface.repaint();
    }

    public void clearCanvasLocal() {
        Graphics2D g2 = canvas.createGraphics();
        g2.setColor(ThemeColors.BG_CARD);
        g2.fillRect(0, 0, CANVAS_W, CANVAS_H);
        g2.dispose();
        if (surface != null) surface.repaint();
    }

    private void paintSegment(Point a, Point b, Color color, int width) {
        Graphics2D g2 = canvas.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(color);
        g2.setStroke(new BasicStroke(Math.max(1, Math.min(24, width)), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawLine(a.x, a.y, b.x, b.y);
        g2.dispose();
    }

    private void exportPng() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File("studyhub-whiteboard.png"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            ImageIO.write(canvas, "png", chooser.getSelectedFile());
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "Export failed: " + e.getMessage(),
                "Export Error", JOptionPane.ERROR_MESSAGE);
        }
    }
}
