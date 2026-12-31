package ui;

import config.PrivacySettings;
import security.NativePrivacy;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.text.ParseException;
import java.util.Locale;
import java.util.TreeSet;
import java.util.prefs.Preferences;

final class PrivacyPanel extends JPanel {
    private final JCheckBox detect = new JCheckBox("Detect sensitive text");
    private final JCheckBox save = new JCheckBox("Save new sensitive entries in encrypted history");
    private final JCheckBox scan = new JCheckBox("Check screenshots and copied pictures for sensitive text");
    private final JCheckBox finder = new JCheckBox("Read single image files copied in Finder");
    private final JCheckBox identify = new JCheckBox("Show the source app and icon");
    private final JCheckBox open = new JCheckBox("Opening or unlocking ClipRetrace");
    private final JCheckBox reveal = new JCheckBox("Revealing a sensitive entry");
    private final JCheckBox rememberReveal = new JCheckBox("Remember Reveal authentication for 1 minute");
    private final JCheckBox copy = new JCheckBox("Copying a sensitive entry");
    private final JCheckBox sleep = new JCheckBox("Lock when the display or Mac sleeps");
    private final JSpinner lock, hide, retention;
    private final DefaultListModel<String> excluded = new DefaultListModel<>();
    private final JList<String> list = new JList<>(excluded);
    private final JCheckBox persistence;

    PrivacyPanel(PrivacySettings original, JCheckBox persistence) {
        this.persistence = persistence;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBorder(BorderFactory.createEmptyBorder(12, 18, 12, 18));
        detect.setSelected(original.detect());
        save.setSelected(original.saveSensitive());
        scan.setSelected(original.scanImages());
        finder.setSelected(original.finderFiles());
        identify.setSelected(original.identifyApps());
        open.setSelected(original.authOpen());
        reveal.setSelected(original.authReveal());
        rememberReveal.setSelected(original.rememberReveal());
        copy.setSelected(original.authCopy());
        sleep.setSelected(original.lockOnSleep());
        excluded.addAll(new TreeSet<>(original.exclusions()));
        lock = spinner(original.lockMinutes(), 0, 1440);
        hide = spinner(original.hideSeconds(), 3, 300);
        retention = spinner(original.retentionDays(), 0, 3650);

        heading("History storage");
        row(persistence);
        note("When enabled, Done confirms AES-256-GCM storage and access to ClipRetrace’s<br>"
                + "own key in macOS Keychain. If access fails, history stays in memory.<br>"
                + "Turn this off for Session-Only History (No Keychain Required).");
        heading("Sensitive content");
        note("Monitoring needs clipboard access to check new copies. Pause it at any time.");
        row(detect);
        note("Skip likely passwords, keys, tokens and financial details. Detection can miss secrets.<br>"
                + "Confidential clipboard flags are honored even when text detection is off.");
        row(save);
        note("Requires encrypted history. Protected entries use a separate Keychain key.<br>"
                + "With saving off, manually marked entries stay encrypted only for this session.");
        row(scan);
        note("Apple Vision checks text in copied images on this Mac. No screen capture.");
        row(finder);
        note("Only when Finder is active and stable. macOS may ask for folder access.");

        heading("Source applications");
        row(identify);
        note("Attribution uses the active app and available clipboard source information.<br>"
                + "With exclusions, ambiguous copies and copies during app switches are skipped.");
        list.setVisibleRowCount(3);
        list.getAccessibleContext().setAccessibleName("Excluded application bundle identifiers");
        var scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(450, 82));
        scroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 82));
        row(scroll);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        JButton add = new JButton("Exclude App…");
        JButton manual = new JButton("Add Bundle ID…");
        JButton remove = new JButton("Remove");
        add.addActionListener(e -> chooseApp());
        manual.addActionListener(e -> addIdentifier(JOptionPane.showInputDialog(this,
                "Application bundle identifier", "com.example.app")));
        remove.addActionListener(e -> {
            for (String id : list.getSelectedValuesList()) excluded.removeElement(id);
            updateControls();
        });
        buttons.add(add);
        buttons.add(manual);
        buttons.add(remove);
        row(buttons);

        heading("Require macOS authentication");
        note("macOS verifies your identity using Touch ID or your device password.<br>"
                + "Changing authentication settings also requires verification.");
        row(open);
        row(reveal);
        rememberReveal.setBorder(BorderFactory.createEmptyBorder(0, 22, 0, 0));
        row(rememberReveal);
        note("One approval covers other reveals for 60 seconds. Locking, hiding the app<br>"
                + "or sleep ends it early. Copy has its own authentication setting.");
        row(copy);
        note("A protected copy stays on this Mac. Other apps here can read the clipboard.<br>"
                + "Hiding or locking history leaves your clipboard unchanged.");
        row(sleep);
        number("Lock after inactivity", lock, "minutes (0 disables)");
        note("Enable authentication on opening to use automatic locking or ⌘L.<br>"
                + "After the first unlock, monitoring continues while history is locked.");
        number("Hide revealed entries after", hide, "seconds");
        heading("Retention");
        number("Expire entries after", retention, "days (0 keeps until removed)");
        note("Expiration runs on startup and once a minute while ClipRetrace is running.<br>"
                + "The entry count and image size limits still apply.");
        persistence.addItemListener(e -> updateControls());
        open.addItemListener(e -> updateControls());
        reveal.addItemListener(e -> updateControls());
        updateControls();
    }

    private void updateControls() {
        if (!excluded.isEmpty()) identify.setSelected(true);
        identify.setEnabled(excluded.isEmpty());
        save.setEnabled(persistence.isSelected());
        rememberReveal.setEnabled(reveal.isSelected());
        lock.setEnabled(open.isSelected());
        sleep.setEnabled(open.isSelected());
    }

    private void chooseApp() {
        FileDialog files = new FileDialog((Dialog) SwingUtilities.getWindowAncestor(this),
                "Choose an app to exclude", FileDialog.LOAD);
        files.setDirectory("/Applications");
        files.setFilenameFilter((folder, name) -> name.endsWith(".app"));
        files.setVisible(true);
        File[] selected = files.getFiles();
        files.dispose();
        if (selected.length == 0) return;
        Thread.ofPlatform().daemon().start(() -> {
            String id = NativePrivacy.available() ? NativePrivacy.bundleId(selected[0].getAbsolutePath()) : null;
            SwingUtilities.invokeLater(() -> {
                if (isDisplayable()) addIdentifier(id == null ? "" : id);
            });
        });
    }

    private void addIdentifier(String input) {
        if (input == null) return;
        String id = input.strip().toLowerCase(Locale.ROOT);
        if (!id.matches("[a-z0-9_.-]{1,255}") || (excluded.size() + 1) * 256 > Preferences.MAX_VALUE_LENGTH) {
            JOptionPane.showMessageDialog(this, "Choose a valid app or enter its bundle ID. Up to 32 exclusions fit.");
        } else if (!excluded.contains(id)) {
            excluded.addElement(id);
            list.setSelectedValue(id, true);
            updateControls();
        }
    }

    PrivacySettings read() throws ParseException {
        lock.commitEdit();
        hide.commitEdit();
        retention.commitEdit();
        var ids = new TreeSet<String>();
        for (int i = 0; i < excluded.size(); i++) ids.add(excluded.get(i));
        return new PrivacySettings(detect.isSelected(), persistence.isSelected() && save.isSelected(),
                identify.isSelected(), ids, scan.isSelected(), finder.isSelected(),
                open.isSelected(), reveal.isSelected(), copy.isSelected(), rememberReveal.isSelected(),
                (int) lock.getValue(),
                sleep.isSelected(), (int) hide.getValue(), (int) retention.getValue());
    }

    private void row(JComponent component) {
        component.setAlignmentX(LEFT_ALIGNMENT);
        if (!(component instanceof JScrollPane)) {
            component.setMaximumSize(new Dimension(Integer.MAX_VALUE, component.getPreferredSize().height));
        }
        add(component);
        add(Box.createVerticalStrut(5));
    }

    private void heading(String text) {
        add(Box.createVerticalStrut(8));
        JLabel label = new JLabel(text);
        label.putClientProperty("FlatLaf.styleClass", "h3");
        row(label);
    }

    private void note(String html) {
        JLabel label = new JLabel("<html>" + html + "</html>");
        label.putClientProperty("FlatLaf.styleClass", "small");
        row(label);
    }

    private static JSpinner spinner(int value, int min, int max) {
        return new JSpinner(new SpinnerNumberModel(value, min, max, 1));
    }

    private void number(String text, JSpinner spinner, String units) {
        JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 1));
        JLabel label = new JLabel(text);
        label.setLabelFor(spinner);
        line.add(label);
        line.add(spinner);
        line.add(new JLabel(units));
        row(line);
    }
}
