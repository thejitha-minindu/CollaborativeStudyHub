package com.studyhub.ui;

import com.studyhub.ui.theme.PillButton;
import com.studyhub.ui.theme.RoundedPanel;
import com.studyhub.ui.theme.ThemeColors;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;

/**
 * Room-synchronized Pomodoro / focus timer bar displayed beneath the top banner host.
 */
public class StudyTimerBar extends RoundedPanel {

    private static final long serialVersionUID = 1L;

    public interface Listener {
        void onAction(String action, int durationSec, String label);
    }

    private final JLabel phaseLabel = new JLabel("Focus Session");
    private final JLabel countdownLabel = new JLabel("25:00");
    private final Timer tickTimer;
    private final Listener listener;
    private final Runnable onCompleted;

    private String state = "IDLE";
    private long endEpochMs = 0L;
    private int pausedRemainingSec = 0;
    private boolean notifiedDone = false;

    public StudyTimerBar(Listener listener, Runnable onCompleted) {
        super(10, ThemeColors.BG_CARD, ThemeColors.BORDER_SUBTLE, 1);
        this.listener = listener;
        this.onCompleted = onCompleted;
        setLayout(new BorderLayout(12, 0));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
        setBorder(BorderFactory.createEmptyBorder(6, 14, 6, 14));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setOpaque(false);
        countdownLabel.setFont(new Font("Monospaced", Font.BOLD, 16));
        countdownLabel.setForeground(ThemeColors.STATUS_TYPING);
        phaseLabel.setFont(ThemeColors.FONT_BOLD);
        phaseLabel.setForeground(ThemeColors.TEXT_PRIMARY);
        left.add(countdownLabel);
        left.add(phaseLabel);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        controls.setOpaque(false);
        PillButton focus25 = miniBtn("25m Focus", ThemeColors.ACCENT_PRIMARY);
        focus25.addActionListener(e -> fire("START", 25 * 60, "Focus"));
        PillButton deep50 = miniBtn("50m Deep", ThemeColors.BG_INPUT);
        deep50.addActionListener(e -> fire("START", 50 * 60, "Deep Work"));
        PillButton break5 = miniBtn("5m Break", ThemeColors.STATUS_ONLINE);
        break5.addActionListener(e -> fire("START", 5 * 60, "Break"));
        PillButton pause = miniBtn("Pause", ThemeColors.BG_INPUT);
        pause.addActionListener(e -> fire("PAUSE", 0, phaseLabel.getText()));
        PillButton reset = miniBtn("Reset", ThemeColors.BG_INPUT);
        reset.addActionListener(e -> fire("RESET", 0, "Focus"));

        controls.add(focus25);
        controls.add(deep50);
        controls.add(break5);
        controls.add(pause);
        controls.add(reset);

        add(left, BorderLayout.WEST);
        add(controls, BorderLayout.EAST);

        tickTimer = new Timer(500, e -> updateDisplay());
        setVisible(false);
    }

    private PillButton miniBtn(String text, java.awt.Color bg) {
        PillButton b = new PillButton(text, bg, ThemeColors.BG_HOVER, ThemeColors.TEXT_PRIMARY, 10);
        b.setFont(ThemeColors.FONT_MUTED);
        b.setPreferredSize(new Dimension(b.getPreferredSize().width - 6, 26));
        return b;
    }

    private void fire(String action, int durationSec, String label) {
        if (listener != null) listener.onAction(action, durationSec, label);
    }

    public void applySync(String newState, long newEndEpochMs, int newRemainingSec, String label) {
        this.state = newState == null ? "IDLE" : newState;
        this.endEpochMs = newEndEpochMs;
        this.pausedRemainingSec = newRemainingSec;
        this.phaseLabel.setText(label == null || label.isEmpty() ? "Focus" : label);
        this.notifiedDone = false;

        if ("RUNNING".equals(this.state)) {
            setVisible(true);
            setBorderColor(ThemeColors.STATUS_TYPING);
            if (!tickTimer.isRunning()) tickTimer.start();
        } else if ("PAUSED".equals(this.state)) {
            setVisible(true);
            setBorderColor(ThemeColors.BORDER_SUBTLE);
            tickTimer.stop();
        } else {
            tickTimer.stop();
            setVisible(false);
        }
        updateDisplay();
        if (getParent() != null) {
            getParent().revalidate();
            getParent().repaint();
        }
    }

    public void toggleOpen() {
        setVisible(!isVisible());
        if (getParent() != null) {
            getParent().revalidate();
            getParent().repaint();
        }
    }

    public void stopTimer() {
        tickTimer.stop();
    }

    private void updateDisplay() {
        int remaining;
        if ("RUNNING".equals(state)) {
            remaining = (int) Math.max(0L, (endEpochMs - System.currentTimeMillis() + 999L) / 1000L);
            if (remaining == 0 && !notifiedDone) {
                notifiedDone = true;
                tickTimer.stop();
                Toolkit.getDefaultToolkit().beep();
                if (onCompleted != null) onCompleted.run();
            }
        } else if ("PAUSED".equals(state)) {
            remaining = pausedRemainingSec;
        } else {
            remaining = 25 * 60;
        }
        int mins = remaining / 60;
        int secs = remaining % 60;
        countdownLabel.setText(String.format("%02d:%02d", mins, secs));
    }
}
