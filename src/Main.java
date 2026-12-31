import config.AppSettings;
import security.NativePrivacy;
import service.HistoryManager;
import ui.AppearanceManager;
import ui.MainWindow;
import ui.WelcomeWindow;
import util.PlatformUtils;
import util.ProjectLibraries;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.channels.FileLock;
import java.util.prefs.BackingStoreException;

public final class Main {
    public static void main(String[] args) {
        if (!System.getProperty("os.name", "").startsWith("Mac")) {
            System.err.println("ClipRetrace requires macOS.");
            return;
        }
        PlatformUtils.configureMac();
        // Also cover image conversions performed internally by AWT.
        javax.imageio.ImageIO.setUseCache(false);
        FileLock lock;
        try {
            lock = PlatformUtils.acquireInstanceLock();
        } catch (IOException | SecurityException failure) {
            alert("Cannot access ~/Library/Application Support/ClipRetrace. Check folder permissions.");
            return;
        }
        if (lock == null) {
            alert("ClipRetrace is already running. Reopen it from the menu bar or Dock.");
            return;
        }

        ProjectLibraries.configureSourceLaunch();
        AppSettings previous = AppSettings.load();
        AppearanceManager themes = new AppearanceManager(previous.appearance());
        SwingUtilities.invokeLater(() -> {
            themes.start();
            AppSettings settings = previous;
            if (AppSettings.needsWelcome()) {
                Boolean encrypted = WelcomeWindow.choose();
                if (encrypted == null) {
                    themes.close();
                    System.exit(0);
                    return;
                }
                settings = previous.withPersistence(encrypted);
                try {
                    settings.rememberStorage();
                } catch (BackingStoreException | SecurityException unavailable) {
                    alert("Your storage choice could not be remembered. You may need to choose again next time.");
                }
            }
            openHistory(lock, settings, themes);
        });
    }

    private static void openHistory(FileLock lock, AppSettings settings, AppearanceManager themes) {
        if (NativePrivacy.available() && !NativePrivacy.initializePolicy(settings.privacy().authenticationFlags())) {
            alert("ClipRetrace could not initialize its authentication policy. Restart the app.");
            return;
        }
        HistoryManager history = new HistoryManager(settings);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                history.close();
            } finally {
                try {
                    lock.channel().close();
                } catch (IOException ignored) {
                    // macOS also releases the lock when the process exits.
                }
            }
        }, "shutdown"));

        new MainWindow(history, settings, themes).setVisible(true);
    }

    private static void alert(String message) {
        SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null, message, "ClipRetrace",
                JOptionPane.INFORMATION_MESSAGE));
    }
}
