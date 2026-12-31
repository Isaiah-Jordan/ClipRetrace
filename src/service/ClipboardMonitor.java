package service;

import config.AppSettings;
import model.ClipboardContent;
import model.SourceApp;
import security.CapturePolicy;
import security.NativePrivacy;
import security.SensitiveDetector;

import javax.swing.SwingUtilities;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One ordered worker. An ignored change is consumed even if the user later switches apps. */
public final class ClipboardMonitor implements AutoCloseable {
    public enum Status { ACTIVE, UNAVAILABLE, IMAGE_TOO_LARGE, TEXT_TOO_LARGE, PRIVACY_UNAVAILABLE }

    private final ClipboardService clipboard;
    private final HistoryManager history;
    private final Consumer<Status> onStatus;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().name("clipboard").daemon().factory());
    private ScheduledFuture<?> polling;
    private AppSettings settings;
    private volatile int generation;
    private Status status = Status.ACTIVE;
    private long previousChange = -1;
    private long previousForeground;

    public ClipboardMonitor(ClipboardService clipboard, HistoryManager history, AppSettings settings,
                            Consumer<Status> onStatus) {
        this.clipboard = clipboard;
        this.history = history;
        this.settings = settings;
        this.onStatus = onStatus;
        worker.setRemoveOnCancelPolicy(true);
    }

    public void start() {
        if (isRunning()) return;
        int session = generation;
        AppSettings policy = settings;
        worker.execute(() -> {
            previousChange = -1;
            previousForeground = 0;
        });
        polling = worker.scheduleWithFixedDelay(() -> poll(session, policy), 0, policy.intervalMs(), TimeUnit.MILLISECONDS);
    }

    public void configure(AppSettings updated) {
        if (settings.equals(updated)) return;
        boolean running = isRunning();
        if (running) stop();
        settings = updated;
        if (running) start();
    }

    private void poll(int session, AppSettings policy) {
        if (session != generation) return;
        if (!NativePrivacy.available()) {
            report(session, Status.PRIVACY_UNAVAILABLE);
            return;
        }
        try {
            var privacy = policy.privacy();
            boolean tracking = privacy.finderFiles() || !privacy.exclusions().isEmpty();
            long before = previousForeground;
            long current = tracking ? NativePrivacy.foregroundStamp() : 0;
            long change = clipboard.changeCount();
            previousForeground = current;
            if (previousChange == -1 || previousChange == change) {
                previousChange = change;
                if (status == Status.UNAVAILABLE) report(session, Status.ACTIVE);
                return;
            }
            // Do not retry an excluded, ambiguous or failed read under a different source identity.
            previousChange = change;
            report(session, Status.ACTIVE);
            CapturePolicy source = CapturePolicy.inspect(privacy, before, current);
            if (source == null || session != generation || change != clipboard.changeCount()) return;
            if (source.marked() && !policy.persistent()) return;
            if (!source.stillAllowed()) return;
            ClipboardContent content = clipboard.read(source, change);
            if (content == null || session != generation || change != clipboard.changeCount()
                    || !source.stillAllowed()) return;
            boolean sensitive = source.marked() || SensitiveDetector.suspect(content, privacy);
            if (sensitive && !(privacy.saveSensitive() && policy.persistent())) return;
            SourceApp app = sensitive ? null : source.application();
            SwingUtilities.invokeLater(() -> {
                if (session == generation && isRunning()) history.addEntry(content, app, sensitive, policy);
            });
        } catch (ClipboardContent.TextTooLargeException tooLarge) {
            report(session, Status.TEXT_TOO_LARGE);
        } catch (ClipboardContent.TooLargeException tooLarge) {
            report(session, Status.IMAGE_TOO_LARGE);
        } catch (LinkageError unavailable) {
            previousChange = -1;
            report(session, Status.PRIVACY_UNAVAILABLE);
        } catch (IOException | UnsupportedFlavorException | RuntimeException failure) {
            if (failure instanceof SecurityException) previousChange = -1;
            report(session, Status.UNAVAILABLE);
        }
    }

    private void report(int session, Status next) {
        if (next != status) {
            status = next;
            SwingUtilities.invokeLater(() -> {
                if (session == generation) onStatus.accept(next);
            });
        }
    }

    public void copy(ClipboardContent content, boolean sensitive, BooleanSupplier valid, Consumer<Boolean> onComplete) {
        worker.execute(() -> {
            try {
                if (!valid.getAsBoolean() || !clipboard.write(content, sensitive, valid)) return;
                try {
                    previousChange = clipboard.changeCount();
                } catch (RuntimeException | LinkageError denied) {
                    previousChange = -1;
                }
                SwingUtilities.invokeLater(() -> onComplete.accept(true));
            } catch (IOException | RuntimeException | LinkageError failure) {
                SwingUtilities.invokeLater(() -> onComplete.accept(false));
            }
        });
    }

    public boolean isRunning() { return polling != null; }

    public void stop() {
        generation++;
        if (polling != null) {
            polling.cancel(false);
            polling = null;
        }
        worker.execute(() -> status = Status.ACTIVE);
    }

    @Override public void close() {
        stop();
        worker.shutdownNow();
    }
}
