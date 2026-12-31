package com.studyhub.ui;

import com.studyhub.common.DataPersistenceManager;
import com.studyhub.ui.theme.ModernScrollBarUI;
import com.studyhub.ui.theme.PillButton;
import com.studyhub.ui.theme.ThemeColors;
import com.studyhub.ui.theme.VectorIcon;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Dimension;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;

/**
 * Real-time synced study checklist panel mounted beside the Room Study Vault.
 */
public class ChecklistPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private final JPanel listContainer = new JPanel();
    private final JTextField inputField = new JTextField();
    private final Consumer<String> onAdd;
    private final Consumer<String> onToggle;
    private final Consumer<String> onDelete;

    public ChecklistPanel(Consumer<String> onAdd, Consumer<String> onToggle, Consumer<String> onDelete) {
        this.onAdd = onAdd;
        this.onToggle = onToggle;
        this.onDelete = onDelete;

        setLayout(new BorderLayout(0, 6));
        setBackground(ThemeColors.BG_PANEL);
        setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));

        JLabel header = new JLabel("STUDY CHECKLIST");
        header.setFont(ThemeColors.FONT_BOLD);
        header.setForeground(ThemeColors.TEXT_MUTED);

        JPanel addRow = new JPanel(new BorderLayout(6, 0));
        addRow.setOpaque(false);
        inputField.setFont(ThemeColors.FONT_MUTED);
        inputField.setBackground(ThemeColors.BG_INPUT);
        inputField.setForeground(ThemeColors.TEXT_PRIMARY);
        inputField.setCaretColor(ThemeColors.TEXT_PRIMARY);
        inputField.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(ThemeColors.BORDER_SUBTLE),
            BorderFactory.createEmptyBorder(4, 6, 4, 6)
        ));
        inputField.setToolTipText("Add a shared task or deadline");
        inputField.addActionListener(e -> submit());

        PillButton addBtn = new PillButton("+", ThemeColors.ACCENT_PRIMARY, ThemeColors.ACCENT_HOVER, ThemeColors.TEXT_PRIMARY, 8);
        addBtn.setPreferredSize(new Dimension(32, 26));
        addBtn.addActionListener(e -> submit());

        addRow.add(inputField, BorderLayout.CENTER);
        addRow.add(addBtn, BorderLayout.EAST);

        JPanel top = new JPanel(new BorderLayout(0, 6));
        top.setOpaque(false);
        top.add(header, BorderLayout.NORTH);
        top.add(addRow, BorderLayout.SOUTH);

        listContainer.setLayout(new BoxLayout(listContainer, BoxLayout.Y_AXIS));
        listContainer.setBackground(ThemeColors.BG_PANEL);
        JScrollPane scroll = new JScrollPane(listContainer);
        scroll.setBorder(null);
        scroll.getViewport().setBackground(ThemeColors.BG_PANEL);
        scroll.getVerticalScrollBar().setUI(new ModernScrollBarUI(4));

        add(top, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        updateTasks(List.of());
    }

    private void submit() {
        String text = inputField.getText().trim();
        if (text.isEmpty()) return;
        inputField.setText("");
        if (onAdd != null) onAdd.accept(text);
    }

    public void updateTasks(List<DataPersistenceManager.TaskRecord> tasks) {
        listContainer.removeAll();
        if (tasks == null || tasks.isEmpty()) {
            JLabel empty = new JLabel("No tasks yet. Add one above!");
            empty.setFont(ThemeColors.FONT_MUTED);
            empty.setForeground(ThemeColors.TEXT_MUTED);
            empty.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
            listContainer.add(empty);
        } else {
            for (DataPersistenceManager.TaskRecord task : tasks) {
                JPanel row = new JPanel(new BorderLayout(4, 0));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
                row.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));

                JCheckBox cb = new JCheckBox(task.isDone()
                    ? "<html><strike><font color='#949BA4'>" + MarkdownFormatter.escapeHtml(task.getText()) + "</font></strike></html>"
                    : task.getText(), task.isDone());
                cb.setOpaque(false);
                cb.setForeground(ThemeColors.TEXT_PRIMARY);
                cb.setFont(ThemeColors.FONT_BODY);
                cb.setToolTipText("Added by " + task.getAuthor());
                cb.addActionListener(e -> { if (onToggle != null) onToggle.accept(task.getTaskId()); });

                JButton del = new JButton(new VectorIcon(VectorIcon.Kind.CLOSE, 12, ThemeColors.TEXT_MUTED));
                del.setContentAreaFilled(false);
                del.setBorderPainted(false);
                del.setFocusPainted(false);
                del.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                del.setToolTipText("Remove task");
                del.addActionListener(e -> { if (onDelete != null) onDelete.accept(task.getTaskId()); });

                row.add(cb, BorderLayout.CENTER);
                row.add(del, BorderLayout.EAST);
                listContainer.add(row);
                listContainer.add(Box.createVerticalStrut(2));
            }
        }
        listContainer.revalidate();
        listContainer.repaint();
    }
}
