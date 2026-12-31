package ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;

/** No history, native privacy services or clipboard monitor exist until setup has finished. */
public final class WelcomeWindow extends JDialog {
    private final JButton confirm = new JButton("Continue");
    private final ButtonGroup group = new ButtonGroup();
    private Boolean choice;

    public static Boolean choose() {
        WelcomeWindow window = new WelcomeWindow();
        window.setVisible(true);
        return window.choice;
    }

    private WelcomeWindow() {
        super((Frame) null, "ClipRetrace", true);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setResizable(false);
        JPanel body = new JPanel();
        body.setBorder(BorderFactory.createEmptyBorder(20, 30, 22, 30));
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        JLabel mark = new JLabel(new ClipboardIcon());
        center(body, mark, 10);
        JLabel title = new JLabel("Welcome to ClipRetrace");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 25f));
        center(body, title, 5);
        center(body, new JLabel("Choose how to keep your clipboard history."), 19);

        JRadioButton encrypted = option(body, "Encrypted History (Recommended)",
                "Keep history between launches. macOS Keychain securely stores<br>"
                + "ClipRetrace’s encryption key. ClipRetrace doesn’t read your<br>"
                + "existing passwords or other credentials.");
        body.add(Box.createVerticalStrut(9));
        option(body, "Session-Only History (No Keychain Required)",
                "Keep new copies in memory until you quit. Any previously<br>"
                + "saved history stays on disk and won’t be opened.");
        body.add(Box.createVerticalStrut(17));
        JLabel privacy = new JLabel("<html><center>Processed on this Mac · No telemetry<br>"
                + "Collection of suspected sensitive items is off by default.</center></html>");
        center(body, privacy, 15);
        confirm.setEnabled(false);
        confirm.setPreferredSize(new Dimension(212, 34));
        confirm.setMaximumSize(confirm.getPreferredSize());
        confirm.putClientProperty("JButton.buttonType", "roundRect");
        confirm.addActionListener(e -> {
            if (group.getSelection() == null) return;
            choice = encrypted.isSelected();
            dispose();
        });
        center(body, confirm, 10);
        JLabel later = new JLabel("Change this later in Settings → Privacy & Security.");
        later.putClientProperty("FlatLaf.styleClass", "small");
        center(body, later, 0);
        setContentPane(body);
        getRootPane().setDefaultButton(confirm);
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        pack();
        setLocationRelativeTo(null);
    }

    private JRadioButton option(JPanel body, String title, String description) {
        JRadioButton button = new JRadioButton("<html><b>" + title + "</b><br>" + description + "</html>") {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color accent = UIManager.getColor("Component.focusColor");
                if (accent == null) accent = new Color(0x007AFF);
                Color color = isSelected() ? accent : getForeground();
                g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), isSelected() ? 24 : 9));
                g.fillRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 18, 18);
                g.setColor(isSelected() ? accent : new Color(color.getRed(), color.getGreen(), color.getBlue(), 48));
                g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 18, 18);
                g.dispose();
                super.paintComponent(graphics);
            }
        };
        button.getAccessibleContext().setAccessibleName(title);
        button.setOpaque(false);
        button.setIconTextGap(10);
        button.setBorder(BorderFactory.createEmptyBorder(13, 15, 13, 15));
        button.setBorderPainted(true);
        button.setMaximumSize(new Dimension(Integer.MAX_VALUE, button.getPreferredSize().height));
        button.addActionListener(e -> confirm.setEnabled(true));
        group.add(button);
        center(body, button, 0);
        return button;
    }

    private static void center(JPanel parent, JComponent child, int bottom) {
        child.setAlignmentX(CENTER_ALIGNMENT);
        parent.add(child);
        parent.add(Box.createVerticalStrut(bottom));
    }

    private static final class ClipboardIcon implements Icon {
        public int getIconWidth() { return 64; }
        public int getIconHeight() { return 64; }
        public void paintIcon(Component c, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.translate(x, y);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setPaint(new GradientPaint(0, 0, new Color(0x48B2FF), 0, 62, new Color(0x1260DE)));
            g.fillRoundRect(1, 1, 62, 62, 28, 28);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawRoundRect(17, 16, 30, 36, 8, 8);
            g.fillRoundRect(24, 11, 16, 10, 7, 7);
            g.drawLine(25, 30, 39, 30);
            g.drawLine(25, 37, 35, 37);
            g.dispose();
        }
    }
}
