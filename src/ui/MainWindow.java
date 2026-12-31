package ui;

import config.AppSettings;
import model.ClipboardContent;
import model.ClipboardEntry;
import security.NativePrivacy;
import security.Vault;
import service.ClipboardMonitor;
import service.ClipboardService;
import service.HistoryManager;
import util.GlobalShortcut;

import javax.swing.*;
import java.awt.*;
import java.awt.desktop.*;
import java.awt.event.AWTEventListener;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static java.awt.Desktop.Action.*;
import static java.awt.event.InputEvent.META_DOWN_MASK;
import static java.awt.event.InputEvent.SHIFT_DOWN_MASK;

public final class MainWindow extends JFrame {
    private final HistoryManager history;
    private final ClipboardMonitor monitor;
    private final AppearanceManager themes;
    private final TrayManager tray = new TrayManager();
    private final GlobalShortcut globalShortcut = new GlobalShortcut(this::openFromShortcut);
    private final JLabel shortcutHint = new JLabel();
    private boolean shortcutAvailable;
    private final boolean hasTray;
    private final HistoryPanel panel;
    private final JPanel content = new JPanel(new BorderLayout(0, 10));
    private final JPanel lockScreen = new JPanel(new GridBagLayout());
    private final JButton unlock = new JButton("Unlock ClipRetrace");
    private final JLabel lockNote = new JLabel("History is locked");
    private final JButton mark = new JButton("Mark as Sensitive");
    private final JButton reveal = new JButton("Reveal");
    private final JLabel status = new JLabel();
    private final JLabel count = new JLabel();
    private final JLabel privacy = new JLabel();
    private final JButton pause = new JButton("Pause");
    private final JButton settingsButton = new JButton("Settings…");
    private final JButton lockButton = new JButton("Lock");
    private final JButton copy = new JButton("Copy to Clipboard");
    private final JButton delete = new JButton("Delete");
    private final JButton clear = new JButton("Clear All");
    private final Timer copied = new Timer(1400, e -> copy.setText("Copy to Clipboard"));
    private AppSettings settings;
    private JDialog dialog;
    private ClipboardMonitor.Status monitorStatus = ClipboardMonitor.Status.ACTIVE;
    private volatile boolean quitting;
    private volatile long accessEpoch;
    private boolean started, locked, unlocking, accessing, applying;
    private List<ClipboardEntry> entries = List.of();
    private ClipboardEntry pendingMark, lastSelection;
    private long lastActivity = System.nanoTime();
    private final AWTEventListener activity = event -> lastActivity = System.nanoTime();
    private final Timer idle = new Timer(1000, e -> checkInactivity());
    private final Timer hide = new Timer(0, e -> conceal());
    private String pendingWarning;

    public MainWindow(HistoryManager history, AppSettings settings, AppearanceManager themes) {
        super("ClipRetrace");
        this.history = history;
        this.settings = settings;
        this.themes = themes;
        monitor = new ClipboardMonitor(new ClipboardService(), history, settings, state -> {
            monitorStatus = state;
            updateMonitoring();
        });
        panel = new HistoryPanel(this::updateSelection, this::copyEntry, this::deleteEntry);
        setMinimumSize(new Dimension(660, 400));
        setSize(780, 610);
        setLocationRelativeTo(null);

        content.setBorder(BorderFactory.createEmptyBorder(10, 16, 14, 16));
        content.add(header(), BorderLayout.NORTH);
        content.add(panel);
        content.add(footer(), BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(copy);
        JPanel controls = new JPanel(new GridLayout(0, 1, 0, 12));
        lockNote.setHorizontalAlignment(SwingConstants.CENTER);
        controls.add(lockNote);
        controls.add(unlock);
        lockScreen.add(controls);
        unlock.addActionListener(e -> requestUnlock());
        lockButton.addActionListener(e -> lock());
        lockButton.setToolTipText("Lock history (⌘L)");
        lockButton.setVisible(settings.privacy().authOpen());
        mark.addActionListener(e -> markSensitive());
        reveal.addActionListener(e -> {
            if (panel.isRevealed()) conceal();
            else requestAccess(Vault.Access.REVEAL);
        });
        hide.setRepeats(false);
        copy.addActionListener(e -> copyEntry());
        copied.setRepeats(false);
        delete.addActionListener(e -> deleteEntry());
        clear.addActionListener(e -> clearHistory());
        pause.addActionListener(e -> toggleMonitoring());
        settingsButton.addActionListener(e -> openSettings());
        updateSelection();
        clear.setEnabled(false);
        settingsButton.setEnabled(false);

        shortcut(KeyEvent.VK_C, this::copyEntry);
        shortcut(KeyEvent.VK_L, () -> { if (!locked && settings.privacy().authOpen()) lock(); });
        shortcut(KeyEvent.VK_F, () -> { if (!locked) panel.focusSearch(); });
        shortcut(KeyEvent.VK_COMMA, this::openSettings);
        shortcut(KeyEvent.VK_W, () -> dispatchEvent(new WindowEvent(this, WindowEvent.WINDOW_CLOSING)));
        shortcut(KeyEvent.VK_Q, this::quit);
        getRootPane().registerKeyboardAction(e -> openGuide(),
                KeyStroke.getKeyStroke(KeyEvent.VK_SLASH, META_DOWN_MASK | SHIFT_DOWN_MASK),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        installDesktopHandlers();
        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent event) { requestUnlock(); }
            @Override public void windowClosing(WindowEvent event) { windowHidden(); }
            @Override public void windowIconified(WindowEvent event) { windowHidden(); }
            @Override public void windowDeiconified(WindowEvent event) { requestUnlock(); }
            @Override public void windowDeactivated(WindowEvent event) { conceal(); }
            @Override public void windowActivated(WindowEvent event) {
                showPendingWarning();
            }
        });
        hasTray = tray.install(this::reopen, this::toggleMonitoring, this::openSettings, this::quit);
        if (hasTray) {
            setDefaultCloseOperation(HIDE_ON_CLOSE);
        } else {
            setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
            addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent event) {
                    setState(ICONIFIED);
                }
            });
        }

        if (settings.privacy().authOpen()) lock();
        else start();
        Thread.ofPlatform().name("shortcut").daemon().start(() -> {
            boolean available = globalShortcut.register();
            SwingUtilities.invokeLater(() -> {
                if (!quitting) {
                    shortcutAvailable = available;
                    shortcutHint.setText(available ? "Show  " + GlobalShortcut.KEYS : "Shortcut unavailable");
                    shortcutHint.setToolTipText(available ? "Control + Command + V opens ClipRetrace from any app."
                            : "Open ClipRetrace from the menu bar or Dock. Another app may use this shortcut.");
                    tray.setShortcut(available ? GlobalShortcut.KEYS : null);
                }
            });
        });
    }

    private void start() {
        if (started) return;
        started = true;
        history.start(this::refreshHistory);
        monitor.start();
        updateMonitoring();
    }

    private void checkInactivity() {
        int minutes = settings.privacy().lockMinutes();
        if (!locked && settings.privacy().authOpen() && minutes > 0
                && System.nanoTime() - lastActivity >= TimeUnit.MINUTES.toNanos(minutes)) lock();
    }

    private void configureInactivity() {
        boolean enabled = !locked && settings.privacy().authOpen() && settings.privacy().lockMinutes() > 0;
        if (enabled == idle.isRunning()) return;
        if (enabled) {
            lastActivity = System.nanoTime();
            // Only events delivered to this process. No system-wide input monitoring.
            Toolkit.getDefaultToolkit().addAWTEventListener(activity,
                    AWTEvent.KEY_EVENT_MASK | AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_WHEEL_EVENT_MASK);
            idle.start();
        } else {
            idle.stop();
            Toolkit.getDefaultToolkit().removeAWTEventListener(activity);
        }
    }

    private void conceal() {
        hide.stop();
        panel.conceal();
        updateSelection();
    }

    private void revokeRevealApproval() {
        if (NativePrivacy.available()) NativePrivacy.revokeAccess(locked);
        // Ignore an authentication result that arrives after a lock or policy change.
        accessEpoch++;
    }

    private void windowHidden() {
        revokeRevealApproval();
        conceal();
        if (settings.privacy().authOpen()) lock();
    }

    private void sleep() {
        revokeRevealApproval();
        conceal();
        if (settings.privacy().authOpen() && settings.privacy().lockOnSleep()) lock();
    }

    private void lock() {
        boolean alreadyLocked = locked;
        locked = true;
        configureInactivity();
        revokeRevealApproval();
        hide.stop();
        if (dialog != null) {
            dialog.dispose();
            themes.apply(settings.appearance());
        }
        panel.clearDisplay();
        entries = List.of();
        pendingMark = null;
        lastSelection = null;
        if (!alreadyLocked && started) history.setLocked(true);
        setContentPane(lockScreen);
        getRootPane().setDefaultButton(unlock);
        revalidate();
        repaint();
    }

    private void requestUnlock() {
        if (!locked || unlocking || quitting || !isShowing() || getState() == ICONIFIED) return;
        unlocking = true;
        unlock.setEnabled(false);
        long epoch = accessEpoch;
        new SwingWorker<Boolean, Void>() {
            @Override protected Boolean doInBackground() {
                return NativePrivacy.available() && NativePrivacy.unlockHistory();
            }

            @Override protected void done() {
                unlocking = false;
                unlock.setEnabled(true);
                if (epoch != accessEpoch || quitting || !locked) return;
                try {
                    if (get()) {
                        locked = false;
                        configureInactivity();
                        SwingUtilities.updateComponentTreeUI(content);
                        setContentPane(content);
                        getRootPane().setDefaultButton(copy);
                        if (started) history.setLocked(false);
                        else start();
                        displayEntries();
                        revalidate();
                        repaint();
                        panel.focusHistory();
                        showPendingWarning();
                        return;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException unavailable) {
                    // Keep the lock screen visible on failure.
                }
                lockNote.setText("Authentication incomplete. History is locked.");
            }
        }.execute();
    }

    private JPanel header() {
        JPanel header = new JPanel(new BorderLayout());
        JPanel info = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        status.putClientProperty("FlatLaf.styleClass", "h3");
        status.setIcon(new Icon() {
            @Override public int getIconWidth() { return 12; }
            @Override public int getIconHeight() { return 12; }
            @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean active = monitor.isRunning() && monitorStatus == ClipboardMonitor.Status.ACTIVE;
                boolean dark = themes.isDark();
                g.setColor(new Color(active ? (dark ? 0x45D483 : 0x16804B) : (dark ? 0xFFB653 : 0xBA6508)));
                g.fillOval(x + 1, y + 1, 10, 10);
                g.dispose();
            }
        });
        info.add(status);
        info.add(count);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton guide = new JButton("Quick Guide");
        guide.setToolTipText("Learn to use ClipRetrace (⌘?)");
        guide.addActionListener(e -> openGuide());
        actions.add(guide);
        actions.add(lockButton);
        actions.add(pause);
        actions.add(settingsButton);
        header.add(info);
        header.add(actions, BorderLayout.EAST);
        return header;
    }

    private JPanel footer() {
        JPanel footer = new JPanel(new BorderLayout(0, 8));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.add(mark);
        actions.add(reveal);
        actions.add(delete);
        actions.add(copy);
        copy.setToolTipText("Copy the full entry (⌘C)");
        copy.putClientProperty("JComponent.minimumWidth", 150);
        footer.add(clear, BorderLayout.WEST);
        footer.add(actions, BorderLayout.EAST);
        privacy.putClientProperty("FlatLaf.styleClass", "small");
        shortcutHint.putClientProperty("FlatLaf.styleClass", "small");
        JPanel notes = new JPanel(new BorderLayout(8, 0));
        notes.add(privacy);
        notes.add(shortcutHint, BorderLayout.EAST);
        footer.add(notes, BorderLayout.SOUTH);
        return footer;
    }

    private void shortcut(int key, Runnable action) {
        getRootPane().registerKeyboardAction(e -> action.run(), KeyStroke.getKeyStroke(key, META_DOWN_MASK),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    private void installDesktopHandlers() {
        if (!Desktop.isDesktopSupported()) {
            return;
        }
        try {
            Desktop desktop = Desktop.getDesktop();
            if (desktop.isSupported(APP_PREFERENCES)) {
                desktop.setPreferencesHandler(e -> SwingUtilities.invokeLater(this::openSettings));
            }
            if (desktop.isSupported(APP_EVENT_REOPENED)) {
                desktop.addAppEventListener((AppReopenedListener) e -> SwingUtilities.invokeLater(this::reopen));
            }
            if (desktop.isSupported(APP_EVENT_HIDDEN)) {
                desktop.addAppEventListener(new AppHiddenListener() {
                    public void appHidden(AppHiddenEvent e) { windowHidden(); }
                    public void appUnhidden(AppHiddenEvent e) { requestUnlock(); }
                });
            }
            if (desktop.isSupported(APP_EVENT_SCREEN_SLEEP)) {
                desktop.addAppEventListener(new ScreenSleepListener() {
                    public void screenAboutToSleep(ScreenSleepEvent e) { sleep(); }
                    public void screenAwoke(ScreenSleepEvent e) {}
                });
            }
            if (desktop.isSupported(APP_EVENT_SYSTEM_SLEEP)) {
                desktop.addAppEventListener(new SystemSleepListener() {
                    public void systemAboutToSleep(SystemSleepEvent e) { sleep(); }
                    public void systemAwoke(SystemSleepEvent e) {}
                });
            }
            if (desktop.isSupported(APP_EVENT_USER_SESSION)) {
                desktop.addAppEventListener(new UserSessionListener() {
                    public void userSessionDeactivated(UserSessionEvent e) { sleep(); }
                    public void userSessionActivated(UserSessionEvent e) {}
                });
            }
            if (desktop.isSupported(APP_QUIT_HANDLER)) {
                desktop.setQuitHandler((event, response) ->
                        SwingUtilities.invokeLater(() -> quit(response::performQuit)));
            }
        } catch (UnsupportedOperationException | SecurityException unavailable) {
            // The window and keyboard controls remain available without Desktop integration.
        }
    }

    private void reopen() {
        if (quitting) {
            return;
        }
        setState(NORMAL);
        setVisible(true);
        toFront();
        requestUnlock();
        if (dialog != null) {
            dialog.toFront();
        }
    }

    private void openFromShortcut() {
        if (quitting) {
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(APP_REQUEST_FOREGROUND)) {
                Desktop.getDesktop().requestForeground(true);
            }
        } catch (SecurityException | UnsupportedOperationException unavailable) {
            // The regular window controls still work without foreground privileges.
        }
        reopen();
        if (dialog == null && !locked) {
            panel.focusHistory();
        }
    }

    private void openGuide() {
        if (!locked && !quitting && dialog == null) {
            accessEpoch++;
            conceal();
            dialog = new QuickGuide(this, shortcutAvailable);
            dialog.setVisible(true);
            dialog = null;
        }
    }

    private void openSettings() {
        if (quitting) return;
        reopen();
        if (!locked && settingsButton.isEnabled() && dialog == null) {
            revokeRevealApproval();
            conceal();
            dialog = new SettingsWindow(this, settings, themes, this::applySettings);
            dialog.setVisible(true);
            dialog = null;
        }
    }

    private void applySettings(AppSettings updated) {
        if (locked || quitting || applying) return;
        applying = true;
        boolean wasRunning = monitor.isRunning();
        if (wasRunning) monitor.stop();
        settingsButton.setEnabled(false);
        pause.setEnabled(false);
        panel.clearDisplay();
        history.applySettings(updated, () -> {
            if (quitting) return;
            applying = false;
            settingsButton.setEnabled(true);
            pause.setEnabled(true);
            themes.apply(settings.appearance());
            if (wasRunning) monitor.start();
            updateMonitoring();
            if (locked && !settings.privacy().authOpen()) {
                locked = false;
                history.setLocked(false);
                setContentPane(content);
                getRootPane().setDefaultButton(copy);
                revalidate();
                repaint();
            }
            displayEntries();
            showPendingWarning();
        });
    }

    private void refreshHistory(HistoryManager.Snapshot snapshot) {
        if (quitting) {
            return;
        }
        if (!settings.equals(snapshot.settings())) revokeRevealApproval();
        boolean enableLock = !settings.privacy().authOpen() && snapshot.settings().privacy().authOpen();
        settings = snapshot.settings();
        lockButton.setVisible(settings.privacy().authOpen());
        mark.setToolTipText(settings.persistent() && settings.privacy().saveSensitive()
                ? "Encrypt and hide this entry."
                : "Remove any saved copy and keep this entry encrypted until you quit.");
        configureInactivity();
        if (enableLock && (!isShowing() || getState() == ICONIFIED)) lock();
        monitor.configure(settings);
        settingsButton.setEnabled(!applying);
        entries = locked ? List.of() : snapshot.entries();
        displayEntries();
        count.setText("·  " + snapshot.entries().size() + " / " + settings.maxHistory() + " entries");
        privacy.setText((settings.persistent() ? "Encrypted on this Mac" :
                snapshot.recovery() ? "Session only · Previous database on disk" : "In memory only")
                + (settings.privacy().detect() ? "   ·   Sensitive text detection on" : "   ·   Text detection off"));
        if (snapshot.warning() != null) {
            pendingWarning = snapshot.warning();
        }
        clear.setEnabled(!snapshot.entries().isEmpty() || snapshot.recovery());
        showPendingWarning();
    }

    private void displayEntries() {
        if (locked || applying || pendingMark != null && entries.contains(pendingMark)) return;
        panel.setEntries(entries, settings.privacy().identifyApps());
        if (pendingMark != null) {
            panel.selectEntry(pendingMark.getId());
            pendingMark = null;
        }
    }

    private void showPendingWarning() {
        // Never reveal a hidden or minimized history window to report a background failure.
        if (pendingWarning != null && isActive() && !locked && !applying && !quitting) {
            String message = pendingWarning;
            pendingWarning = null;
            JOptionPane.showMessageDialog(this, message, "ClipRetrace", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void updateSelection() {
        ClipboardEntry entry = panel.selected();
        if (lastSelection != entry) {
            accessEpoch++;
            lastSelection = entry;
        }
        boolean selected = !locked && entry != null;
        boolean protectedEntry = selected && entry.sensitive();
        copy.setEnabled(selected && !accessing);
        delete.setEnabled(selected);
        mark.setVisible(!protectedEntry);
        mark.setEnabled(selected);
        reveal.setVisible(protectedEntry);
        reveal.setText(panel.isRevealed() ? "Hide" : "Reveal");
        reveal.setEnabled(!accessing || panel.isRevealed());
        if (!panel.isRevealed()) hide.stop();
    }

    private void markSensitive() {
        ClipboardEntry entry = panel.selected();
        if (locked || quitting || entry == null || entry.sensitive()) return;
        pendingMark = entry;
        panel.clearDisplay();
        history.markSensitive(entry);
    }

    private void requestAccess(Vault.Access action) {
        ClipboardEntry entry = panel.selected();
        if (locked || quitting || accessing || entry == null || !entry.sensitive()) return;
        accessing = true;
        updateSelection();
        long epoch = ++accessEpoch;
        boolean legacy = entry.sealed().legacy();
        new SwingWorker<ClipboardContent, Void>() {
            @Override protected ClipboardContent doInBackground() throws Exception {
                ClipboardContent result = Vault.access(entry, action);
                if (legacy) history.persistKeyUpgrade(entry);
                return result;
            }

            @Override protected void done() {
                accessing = false;
                updateSelection();
                if (quitting) return;
                boolean valid = currentRequest(entry, epoch);
                try {
                    var result = get();
                    if (!valid) return;
                    if (action == Vault.Access.COPY) {
                        writeClipboard(result, true);
                    } else {
                        showAfterAuthentication(entry, result, epoch);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException denied) {
                    if (denied.getCause() instanceof Vault.KeyUnavailableException) {
                        history.keyUnavailable(entry);
                    } else if (valid) {
                        JOptionPane.showMessageDialog(MainWindow.this,
                                "Access was canceled or the protected entry could not be unlocked.");
                    }
                }
            }
        }.execute();
    }

    private boolean currentRequest(ClipboardEntry entry, long epoch) {
        return !locked && !quitting && epoch == accessEpoch && dialog == null && isShowing()
                && getState() != ICONIFIED && panel.selected() == entry;
    }

    private void showAfterAuthentication(ClipboardEntry entry, ClipboardContent content, long epoch) {
        // The macOS authentication panel can return its result before this window gets focus back.
        // Wait briefly for focus, never display a secret behind another app or on a stale selection.
        long start = System.nanoTime();
        Timer wait = new Timer(40, null);
        wait.addActionListener(event -> {
            if (!currentRequest(entry, epoch) || System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(2)) {
                wait.stop();
            } else if (isActive()) {
                wait.stop();
                panel.reveal(entry, content);
                hide.setInitialDelay(1000 * settings.privacy().hideSeconds());
                hide.restart();
                updateSelection();
            }
        });
        wait.setInitialDelay(0);
        wait.start();
    }

    private void copyEntry() {
        ClipboardEntry selected = panel.selected();
        if (locked || selected == null || quitting || accessing) {
            return;
        }
        if (selected.sensitive()) requestAccess(Vault.Access.COPY);
        else writeClipboard(selected.getContent(), false);
    }

    private void writeClipboard(ClipboardContent content, boolean sensitive) {
        long epoch = accessEpoch;
        monitor.copy(content, sensitive, () -> !quitting && epoch == accessEpoch, success -> {
            if (quitting || epoch != accessEpoch) {
                return;
            }
            if (success) {
                copy.setText("Copied");
                copied.restart();
            } else {
                JOptionPane.showMessageDialog(this, "Clipboard unavailable. Try copying again.",
                        "Copy Failed", JOptionPane.WARNING_MESSAGE);
            }
        });
    }

    private void deleteEntry() {
        ClipboardEntry selected = panel.selected();
        if (!locked && selected != null) {
            accessEpoch++;
            conceal();
            history.removeEntry(selected);
        }
    }

    private void clearHistory() {
        if (locked || applying) return;
        accessEpoch++;
        conceal();
        int result = JOptionPane.showOptionDialog(this,
                "Delete all history, including saved entries and entries hidden by search?\n"
                        + "This leaves the system clipboard unchanged.",
                "Clear Clipboard History", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE,
                null, new String[]{"Clear All", "Cancel"}, "Cancel");
        if (result == 0 && !locked) {
            history.clearHistory();
        }
    }

    private void toggleMonitoring() {
        if (locked || applying || !started || quitting) return;
        if (monitor.isRunning()) {
            monitor.stop();
        } else {
            monitor.start();
        }
        monitorStatus = ClipboardMonitor.Status.ACTIVE;
        updateMonitoring();
    }

    private void updateMonitoring() {
        boolean active = monitor.isRunning();
        pause.setText(active ? "Pause" : "Resume");
        status.setText(!active ? "Monitoring paused" : switch (monitorStatus) {
            case ACTIVE -> "Monitoring active";
            case UNAVAILABLE -> "Clipboard unavailable";
            case IMAGE_TOO_LARGE -> "Large image skipped";
            case TEXT_TOO_LARGE -> "Large text skipped";
            case PRIVACY_UNAVAILABLE -> "Privacy checks unavailable";
        });
        if (monitorStatus == ClipboardMonitor.Status.TEXT_TOO_LARGE) {
            status.setToolTipText("Monitoring continues. Text copies over 1 MiB are skipped.");
        } else if (monitorStatus == ClipboardMonitor.Status.PRIVACY_UNAVAILABLE) {
            status.setToolTipText("Capture stopped. Rebuild ClipRetrace with its macOS privacy library.");
        } else if (monitorStatus == ClipboardMonitor.Status.IMAGE_TOO_LARGE) {
            status.setToolTipText("Monitoring continues. Images over 40 megapixels or 128 MiB are skipped.");
        } else if (monitorStatus == ClipboardMonitor.Status.UNAVAILABLE) {
            status.setToolTipText("Retrying. Check ClipRetrace’s clipboard access in System Settings.");
        } else if (!hasTray) {
            status.setToolTipText("Menu bar unavailable. Closing minimizes to the Dock. Quit with ⌘Q.");
        } else {
            status.setToolTipText(null);
        }
        tray.setMonitoring(active);
    }

    private void quit() {
        quit(() -> System.exit(0));
    }

    private void quit(Runnable exit) {
        if (!quitting) {
            quitting = true;
            locked = true;
            revokeRevealApproval();
            hide.stop();
            idle.stop();
            Toolkit.getDefaultToolkit().removeAWTEventListener(activity);
            panel.clearDisplay();
            copied.stop();
            monitor.close();
            themes.close();
            tray.close();
            dispose();
            Thread.ofPlatform().name("quit").start(() -> {
                globalShortcut.close();
                exit.run();
            });
        }
    }
}
