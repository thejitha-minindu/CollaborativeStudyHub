package com.studyhub.ui;

import com.studyhub.ui.theme.RoundedPanel;
import com.studyhub.ui.theme.ThemeColors;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.function.IntConsumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;

/**
 * Interactive poll / quiz card rendered inside the chat feed with live percentage bars.
 */
public class PollCard extends RoundedPanel {

    private static final long serialVersionUID = 1L;

    private final String pollId;
    private final JLabel metaLabel = new JLabel();
    private final JLabel questionLabel = new JLabel();
    private final JPanel optionsContainer = new JPanel();
    private final IntConsumer onVote;

    public PollCard(String pollId, String creator, String question, int correctIdx,
                    List<String> options, List<Integer> votes, int myVote, IntConsumer onVote) {
        super(12, ThemeColors.BG_CARD, ThemeColors.ACCENT_PRIMARY, 1);
        this.pollId = pollId;
        this.onVote = onVote;
        setLayout(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));

        JPanel head = new JPanel();
        head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
        head.setOpaque(false);
        metaLabel.setFont(ThemeColors.FONT_MUTED);
        metaLabel.setForeground(ThemeColors.ACCENT_PRIMARY);
        questionLabel.setFont(ThemeColors.FONT_HEADER);
        questionLabel.setForeground(ThemeColors.TEXT_PRIMARY);
        head.add(metaLabel);
        head.add(Box.createVerticalStrut(3));
        head.add(questionLabel);

        optionsContainer.setLayout(new BoxLayout(optionsContainer, BoxLayout.Y_AXIS));
        optionsContainer.setOpaque(false);

        add(head, BorderLayout.NORTH);
        add(optionsContainer, BorderLayout.CENTER);
        update(creator, question, correctIdx, options, votes, myVote);
    }

    public String getPollId() {
        return pollId;
    }

    public void update(String creator, String question, int correctIdx,
                       List<String> options, List<Integer> votes, int myVote) {
        int totalVotes = 0;
        for (int v : votes) totalVotes += v;
        boolean quiz = correctIdx >= 0;
        metaLabel.setText((quiz ? "QUIZ" : "POLL") + " • by " + creator + " • " + totalVotes + " vote" + (totalVotes == 1 ? "" : "s"));
        questionLabel.setText("<html>" + MarkdownFormatter.escapeHtml(question) + "</html>");

        optionsContainer.removeAll();
        for (int i = 0; i < options.size(); i++) {
            final int idx = i;
            int count = i < votes.size() ? votes.get(i) : 0;
            int pct = totalVotes == 0 ? 0 : (count * 100) / totalVotes;
            boolean selected = myVote == i;
            boolean reveal = quiz && myVote >= 0;
            Color barColor = ThemeColors.ACCENT_PRIMARY;
            if (reveal && i == correctIdx) barColor = ThemeColors.STATUS_ONLINE;
            else if (reveal && selected && i != correctIdx) barColor = ThemeColors.STATUS_DANGER;
            else if (!selected) barColor = new Color(0x45, 0x4A, 0x62);

            OptionRow row = new OptionRow(options.get(i), count, pct, selected, barColor);
            row.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (onVote != null) onVote.accept(idx);
                }
            });
            optionsContainer.add(row);
            if (i + 1 < options.size()) optionsContainer.add(Box.createVerticalStrut(5));
        }
        revalidate();
        repaint();
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    private static final class OptionRow extends JPanel {
        private final int pct;
        private final Color barColor;
        private final boolean selected;

        OptionRow(String label, int count, int pct, boolean selected, Color barColor) {
            this.pct = pct;
            this.barColor = barColor;
            this.selected = selected;
            setLayout(new BorderLayout(8, 0));
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));

            JLabel textLbl = new JLabel((selected ? "✓ " : "") + label);
            textLbl.setFont(selected ? ThemeColors.FONT_BOLD : ThemeColors.FONT_BODY);
            textLbl.setForeground(ThemeColors.TEXT_PRIMARY);

            JLabel statLbl = new JLabel(pct + "% (" + count + ")");
            statLbl.setFont(ThemeColors.FONT_MUTED);
            statLbl.setForeground(ThemeColors.TEXT_MUTED);

            add(textLbl, BorderLayout.CENTER);
            add(statLbl, BorderLayout.EAST);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();
            g2.setColor(ThemeColors.BG_INPUT);
            g2.fillRoundRect(0, 0, w, h, 8, 8);
            if (pct > 0) {
                int fillW = Math.max(8, (w * pct) / 100);
                g2.setColor(new Color(barColor.getRed(), barColor.getGreen(), barColor.getBlue(), 110));
                g2.fillRoundRect(0, 0, fillW, h, 8, 8);
            }
            if (selected) {
                g2.setColor(barColor);
                g2.drawRoundRect(0, 0, w - 1, h - 1, 8, 8);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }
}
