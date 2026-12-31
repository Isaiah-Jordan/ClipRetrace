package ui;

import config.AppSettings.Appearance;
import util.MacServices;
import util.ProjectLibraries;

import javax.swing.LookAndFeel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import java.awt.Window;
import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Keep the system appearance current without running a process on the EDT. */
public final class AppearanceManager implements AutoCloseable {
    private static final String LIGHT = "com.formdev.flatlaf.themes.FlatMacLightLaf";
    private static final String DARK = "com.formdev.flatlaf.themes.FlatMacDarkLaf";
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("appearance").daemon().factory());
    private volatile Appearance appearance;
    private boolean systemDark;

    public AppearanceManager(Appearance appearance) {
        this.appearance = appearance;
        systemDark = isSystemDark();
    }

    public void start() {
        apply(appearance);
        worker.scheduleWithFixedDelay(this::checkAppearance, 3, 3, TimeUnit.SECONDS);
    }

    private void checkAppearance() {
        if (appearance == Appearance.SYSTEM) {
            boolean dark = isSystemDark();
            SwingUtilities.invokeLater(() -> {
                if (systemDark != dark && appearance == Appearance.SYSTEM && !worker.isShutdown()) {
                    systemDark = dark;
                    apply(appearance);
                }
            });
        }
    }

    public void apply(Appearance selection) {
        Appearance previous = appearance;
        appearance = selection;
        if (selection == Appearance.SYSTEM && previous != selection) {
            worker.execute(this::checkAppearance);
        }
        boolean dark = switch (selection) {
            case LIGHT -> false;
            case DARK -> true;
            case SYSTEM -> systemDark;
        };
        String theme = dark ? DARK : LIGHT;
        if (theme.equals(UIManager.getLookAndFeel().getClass().getName())) {
            return;
        }
        try {
            UIManager.setLookAndFeel(ProjectLibraries.create(theme, LookAndFeel.class));
            for (Window window : Window.getWindows()) {
                SwingUtilities.updateComponentTreeUI(window);
            }
        } catch (ReflectiveOperationException | UnsupportedLookAndFeelException | LinkageError unavailable) {
            System.err.println("FlatLaf unavailable. Run ./build.sh build to install the project libraries.");
        }
    }

    public boolean isDark() {
        return DARK.equals(UIManager.getLookAndFeel().getClass().getName());
    }

    private static boolean isSystemDark() {
        try {
            return MacServices.isDark();
        } catch (RuntimeException | LinkageError unavailable) {
            try {
                Process process = new ProcessBuilder("/usr/bin/defaults", "read", "-g", "AppleInterfaceStyle")
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    return false;
                }
                try (var input = process.getInputStream()) {
                    return new String(input.readAllBytes()).trim().equalsIgnoreCase("Dark");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | SecurityException ignored) {
                // Fall back to the light theme if macOS did not supply a preference.
            }
            return false;
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }
}
