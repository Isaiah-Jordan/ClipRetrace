package ui;

import config.AppSettings;
import config.AppSettings.Appearance;
import config.PrivacySettings;
import util.MacServices;
import util.MacServices.LoginStatus;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.text.ParseException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

public final class SettingsWindow extends JDialog {
    private final AppSettings original;
    private final AppearanceManager themes;
    private final Consumer<AppSettings> save;
    private final JComboBox<Appearance> appearance = new JComboBox<>(Appearance.values());
    private final JSpinner limit;
    private final JSpinner interval;
    private final JCheckBox persistent = new JCheckBox("Encrypted History · Save between launches");
    private final PrivacyPanel privacyPanel;
    private final JCheckBox login = new JCheckBox("Launch at login");
    private final JLabel loginNote = new JLabel("Checking availability…");
    private final JButton done = new JButton("Done");
    private final JButton cancel = new JButton("Cancel");
    private LoginStatus loginStatus = LoginStatus.UNAVAILABLE;

    public SettingsWindow(JFrame parent, AppSettings settings, AppearanceManager themes,
                          Consumer<AppSettings> save) {
        super(parent, "ClipRetrace Settings", true);
        this.original = settings;
        this.themes = themes;
        this.save = save;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                cancel.doClick();
            }
        });

        appearance.setSelectedItem(settings.appearance());
        appearance.addActionListener(e -> themes.apply((Appearance) appearance.getSelectedItem()));
        limit = new JSpinner(new SpinnerNumberModel(settings.maxHistory(), 1, AppSettings.MAX_ENTRIES, 1));
        interval = new JSpinner(new SpinnerNumberModel(settings.intervalMs(), AppSettings.MIN_INTERVAL,
                AppSettings.MAX_INTERVAL, 100));
        persistent.setSelected(settings.persistent());
        privacyPanel = new PrivacyPanel(settings.privacy(), persistent);
        login.setEnabled(false);

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(14, 20, 12, 20));
        addRow(panel, 0, "Appearance", appearance);
        addRow(panel, 1, "Maximum entries", limit);
        addRow(panel, 2, "Check clipboard every", interval);
        addCell(panel, new JLabel("ms"), 2, 2, 1);
        addCell(panel, new JSeparator(), 0, 3, 3);
        JLabel privacy = new JLabel("""
                <html>Choose encrypted or session-only history under<br>
                <b>Privacy &amp; Security</b>.<br><br>
                Text copies up to 1 MiB share a 16 MiB history budget.<br>
                Images share a 128 MiB limit. Pictures over 40 megapixels<br>
                are skipped. The oldest items expire first.</html>
                """.strip());
        addCell(panel, privacy, 0, 5, 3);
        addCell(panel, new JSeparator(), 0, 6, 3);
        JButton loginItems = new JButton("Login Items…");
        loginItems.addActionListener(e -> openLoginItems());
        JPanel loginRow = new JPanel(new BorderLayout(8, 0));
        loginRow.add(login);
        loginRow.add(loginItems, BorderLayout.EAST);
        addCell(panel, loginRow, 0, 7, 3);
        loginNote.putClientProperty("FlatLaf.styleClass", "small");
        addCell(panel, loginNote, 0, 8, 3);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.add(cancel);
        actions.add(done);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("General", panel);
        JScrollPane scroll = new JScrollPane(privacyPanel);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.setPreferredSize(new Dimension(570, 485));
        tabs.addTab("Privacy & Security", scroll);
        actions.setBorder(BorderFactory.createEmptyBorder(8, 10, 12, 10));
        add(tabs);
        add(actions, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(done);
        getRootPane().registerKeyboardAction(e -> cancel.doClick(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        cancel.addActionListener(e -> {
            themes.apply(original.appearance());
            dispose();
        });
        done.addActionListener(e -> commit());
        pack();
        setMinimumSize(new Dimension(Math.max(454, getWidth()), getHeight()));
        setLocationRelativeTo(parent);
        requestLoginStatus(null, () -> {});
    }

    private static void addRow(JPanel panel, int row, String text, JComponent component) {
        JLabel label = new JLabel(text);
        label.setLabelFor(component);
        addCell(panel, label, 0, row, 1);
        addCell(panel, component, 1, row, 1);
    }

    private static void addCell(JPanel panel, Component component, int x, int y, int width) {
        GridBagConstraints cell = new GridBagConstraints();
        cell.gridx = x;
        cell.gridy = y;
        cell.gridwidth = width;
        cell.weightx = x == 1 ? 1 : 0;
        cell.fill = GridBagConstraints.HORIZONTAL;
        cell.insets = new Insets(5, 4, 5, 4);
        panel.add(component, cell);
    }

    private void commit() {
        PrivacySettings privacy;
        try {
            limit.commitEdit();
            interval.commitEdit();
            privacy = privacyPanel.read();
        } catch (ParseException invalid) {
            JOptionPane.showMessageDialog(this, "Check the number ranges in General and Privacy & Security.");
            return;
        }
        AppSettings updated = new AppSettings((Appearance) appearance.getSelectedItem(),
                (int) limit.getValue(), persistent.isSelected(), (int) interval.getValue(), privacy);
        if (original.persistent() && !updated.persistent()
                && JOptionPane.showConfirmDialog(this, "Delete saved history from this Mac? Ordinary entries "
                + "will remain in memory until you quit.", "Stop Saving History",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        if (original.privacy().saveSensitive() && !privacy.saveSensitive()
                && JOptionPane.showConfirmDialog(this, "Remove previously saved sensitive entries?",
                "Stop Saving Sensitive Entries", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        if (privacy.retentionDays() > 0 && (original.privacy().retentionDays() == 0 ||
                privacy.retentionDays() < original.privacy().retentionDays())
                && JOptionPane.showConfirmDialog(this, "Delete entries older than the new retention period?",
                "Shorten Retention", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        if (updated.maxHistory() < original.maxHistory()
                && JOptionPane.showConfirmDialog(this, "Remove any entries above the new limit, oldest first?",
                "Reduce History Limit", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
            return;
        }
        Runnable finish = () -> {
            save.accept(updated);
            dispose();
        };
        if (login.isEnabled() && login.isSelected() != (loginStatus != LoginStatus.OFF)) {
            done.setEnabled(false);
            cancel.setEnabled(false);
            login.setEnabled(false);
            appearance.setEnabled(false);
            limit.setEnabled(false);
            interval.setEnabled(false);
            persistent.setEnabled(false);
            requestLoginStatus(login.isSelected(), finish);
        } else {
            finish.run();
        }
    }

    private void openLoginItems() {
        Thread.ofPlatform().daemon().start(() -> {
            try {
                MacServices.openLoginItems();
            } catch (RuntimeException | LinkageError failure) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                        "Open Login Items in System Settings and add ClipRetrace from Applications."));
            }
        });
    }

    private void requestLoginStatus(Boolean enable, Runnable finished) {
        new SwingWorker<LoginStatus, Void>() {
            @Override protected LoginStatus doInBackground() {
                return MacServices.loginStatus(enable);
            }

            @Override protected void done() {
                if (!isDisplayable()) {
                    return;
                }
                try {
                    loginStatus = get();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failure) {
                    loginStatus = LoginStatus.UNAVAILABLE;
                }
                login.setEnabled(loginStatus != LoginStatus.UNAVAILABLE && loginStatus != LoginStatus.DEVELOPMENT);
                login.setSelected(loginStatus == LoginStatus.ON || loginStatus == LoginStatus.NEEDS_APPROVAL);
                loginNote.setText(switch (loginStatus) {
                    case DEVELOPMENT -> "Development mode. Open ClipRetrace from Applications.";
                    case UNAVAILABLE -> "Use Login Items to add ClipRetrace from Applications.";
                    case NEEDS_APPROVAL -> "Allow ClipRetrace in Login Items to finish setup.";
                    default -> "Managed by macOS in System Settings → General → Login Items.";
                });
                if (enable != null && loginStatus != (enable ? LoginStatus.ON : LoginStatus.OFF)) {
                    String message = loginStatus == LoginStatus.NEEDS_APPROVAL
                            ? "macOS requires approval. Allow ClipRetrace in Login Items."
                            : "macOS did not confirm the change. You can manage ClipRetrace in Login Items.";
                    if (JOptionPane.showOptionDialog(SettingsWindow.this, message, "Launch at Login",
                            JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null,
                            new String[]{"Open Login Items", "Close"}, "Close") == 0) {
                        openLoginItems();
                    }
                }
                finished.run();
            }
        }.execute();
    }
}
