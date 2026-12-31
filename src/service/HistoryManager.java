package service;

import config.AppSettings;
import database.ClipboardRepository;
import database.DatabaseManager;
import model.ClipboardContent;
import model.ClipboardEntry;
import model.SourceApp;
import security.NativePrivacy;
import security.SensitiveDetector;
import security.Vault;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.prefs.BackingStoreException;

/** All mutations, policy changes and encrypted database writes share one worker. */
public final class HistoryManager implements AutoCloseable {
    public record Snapshot(List<ClipboardEntry> entries, AppSettings settings, String warning, boolean recovery) {}

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("history").daemon().factory());
    private final ArrayList<ClipboardEntry> history = new ArrayList<>();
    private final byte[] salt = new SecureRandom().generateSeed(32);
    private byte[] lastFingerprint;
    private long lastId;
    private AppSettings settings;
    private ClipboardRepository repository;
    private boolean sealed;
    private volatile long lockRevision;
    private volatile boolean lockRequested;
    private Consumer<Snapshot> onUpdate;
    private long nextId = 1;
    private long nextSessionId = -1;
    private boolean recovery;
    private String warning;

    public HistoryManager(AppSettings settings) { this.settings = settings; }

    public void start(Consumer<Snapshot> onUpdate) {
        this.onUpdate = onUpdate;
        submit(() -> {
            if (settings.persistent()) {
                boolean migrated = DatabaseManager.migrate(settings.privacy());
                repository = new ClipboardRepository(settings.privacy());
                history.addAll(repository.load());
                if (!history.isEmpty()) nextId = Math.addExact(history.getFirst().getId(), 1);
                if (migrated) {
                    warning = "Existing history was encrypted. Previously saved sensitive entries were kept hidden.";
                } else {
                    protectExisting();
                }
            } else if (DatabaseManager.exists()) {
                recovery = true;
            }
            return true;
        });
        worker.scheduleWithFixedDelay(() -> update(this::expire), 1, 1, TimeUnit.MINUTES);
    }

    public void setLocked(boolean locked) {
        lockRequested = locked;
        long revision = ++lockRevision;
        submit(() -> {
            if (locked) {
                sealed = true;
            } else if (sealed) {
                if (revision != lockRevision) return false;
                try {
                    Vault.restore(history);
                    sealed = false;
                } catch (IOException | RuntimeException | LinkageError failure) {
                    // A second lock can interrupt restoration. Keep the original ciphertext for the next unlock.
                    if (revision != lockRevision || lockRequested) return false;
                    warning = "Session history could not be unlocked. Lock and unlock ClipRetrace to retry.";
                }
            }
            return true;
        });
    }

    public void addEntry(ClipboardContent content, SourceApp source, boolean sensitive, AppSettings capturedUnder) {
        submit(() -> {
            if (!capturedUnder.equals(settings) || (source != null && settings.privacy().excludes(source.id()))) {
                return false;
            }
            if (sensitive && (!settings.privacy().saveSensitive() || repository == null)) return false;
            if (content.textBytes() > ClipboardContent.TEXT_LIMIT) return false;
            byte[] fingerprint = fingerprint(content);
            if (!history.isEmpty()) {
                var first = history.getFirst();
                if ((lastId == first.getId() && Arrays.equals(lastFingerprint, fingerprint))
                        || (!first.sensitive() && first.locked() == null && first.getContent().sameAs(content))) return false;
            }
            // Session entries cannot collide with existing database IDs if encrypted storage is enabled later.
            long id = repository == null ? nextSessionId-- : nextId++;
            var entry = new ClipboardEntry(id, LocalDateTime.now(), content, source);
            if (sensitive) entry = Vault.protect(entry, true);
            if (entry.textBytes() > 0) {
                long bytes = history.stream().mapToLong(ClipboardEntry::textBytes).sum();
                // Never silently truncate a legacy database that already exceeds the new limit.
                if (bytes > ClipboardContent.TEXT_BUDGET) {
                    warning = "Text history exceeds 16 MiB. Remove older text entries to capture new text.";
                    return true;
                }
                bytes += entry.textBytes();
                for (int i = history.size() - 1; i >= 0 && bytes > ClipboardContent.TEXT_BUDGET; i--) {
                    int size = history.get(i).textBytes();
                    if (size != 0) {
                        bytes -= size;
                        history.remove(i);
                    }
                }
            }
            lastFingerprint = fingerprint;
            lastId = entry.getId();
            history.addFirst(entry);
            return true;
        });
    }

    // A session-salted fingerprint avoids retaining the last protected plaintext for deduplication.
    private byte[] fingerprint(ClipboardContent content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            digest.update((byte) (content.isImage() ? 1 : 0));
            return digest.digest(content.isImage() ? content.png() : content.label().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public void markSensitive(ClipboardEntry entry) {
        submit(() -> {
            int index = history.indexOf(entry);
            if (index < 0 || entry.sensitive()) return false;
            boolean save = repository != null && settings.privacy().saveSensitive();
            try {
                history.set(index, Vault.protect(entry, save));
            } catch (IOException | RuntimeException | LinkageError failure) {
                history.remove(index);
                if (save) {
                    // Remove the old ordinary record before dropping the persistent connection.
                    repository.synchronize(history, settings.privacy());
                    fallback("Keychain protection failed. Switched to session-only history.");
                    try {
                        history.add(Math.min(index, history.size()), Vault.protect(entry, false));
                        return true;
                    } catch (IOException | RuntimeException | LinkageError unavailable) {
                        // Do not expose a failed mark as an ordinary entry.
                    }
                }
                warning = "Protection failed. The entry was removed from history.";
            }
            return true;
        });
    }

    public void removeEntry(ClipboardEntry entry) {
        submit(() -> history.remove(entry));
    }

    public void persistKeyUpgrade(ClipboardEntry entry) {
        submit(() -> repository != null && history.contains(entry));
    }

    public void keyUnavailable(ClipboardEntry entry) {
        submit(() -> {
            if (repository == null || !history.contains(entry)) return false;
            fallback("ClipRetrace could not access its protected key. History is now session-only. "
                    + "Saved history remains on disk. Retry in Settings → Privacy & Security.");
            return true;
        });
    }

    public void clearHistory() {
        submit(() -> {
            history.clear();
            lastFingerprint = null;
            if (repository == null) DatabaseManager.removeSavedHistory();
            recovery = false;
            return true;
        });
    }

    public void applySettings(AppSettings updated, Runnable finished) {
        submit(() -> {
            var old = settings.privacy();
            List<ClipboardEntry> restored = null;
            boolean verify = old.needsVerification(updated.privacy());
            if (lockRequested || sealed) return false;
            if (verify && (!NativePrivacy.available() ||
                    !NativePrivacy.approvePolicy(updated.privacy().authenticationFlags()))) {
                warning = "Authentication was not completed. Your protection settings are unchanged.";
                return true;
            }
            if (updated.persistent() && repository == null) {
                if (recovery || DatabaseManager.exists()) {
                    if (history.stream().anyMatch(e -> e.getId() > 0)) {
                        warning = "A previous write failed. Restart ClipRetrace before retrying storage "
                                + "to avoid overwriting saved entries.";
                        return true;
                    }
                    DatabaseManager.migrate(updated.privacy());
                }
                repository = new ClipboardRepository(updated.privacy());
                restored = repository.load();
            }
            if (lockRequested || (verify && !NativePrivacy.commitPolicy(updated.privacy().authenticationFlags()))) {
                if (!settings.persistent()) {
                    closeRepository();
                    history.removeIf(e -> e.sensitive() && e.sealed().persistent());
                    recovery = DatabaseManager.exists();
                }
                warning = "Settings were not applied. Unlock ClipRetrace and try again.";
                return true;
            }
            if (restored != null) {
                if (!restored.isEmpty()) nextId = Math.addExact(restored.getFirst().getId(), 1);
                for (int i = history.size() - 1; i >= 0; i--) {
                    var entry = history.get(i);
                    if (!entry.sensitive()) {
                        history.set(i, new ClipboardEntry(nextId++, entry.getTimestamp(),
                                entry.getContent(), entry.source()));
                    }
                }
                history.addAll(restored);
                recovery = false;
            }
            if (!updated.persistent() || (old.saveSensitive() && !updated.privacy().saveSensitive())) {
                history.removeIf(e -> e.sensitive() && e.sealed().persistent());
            }
            settings = updated;
            if (!settings.persistent() && repository != null) {
                closeRepository();
                DatabaseManager.removeSavedHistory();
            }
            if (restored != null || (!old.detect() && updated.privacy().detect()) ||
                    (!old.scanImages() && updated.privacy().scanImages())) protectExisting();
            try {
                settings.save();
            } catch (BackingStoreException | SecurityException failure) {
                warning = "Could not save settings. Changes may not survive a restart.";
            }
            return true;
        });
        // Queued after the final snapshot, including on cancellation or failure.
        worker.execute(() -> SwingUtilities.invokeLater(finished));
    }

    private void protectExisting() throws IOException {
        expire();
        try {
            for (int i = 0; i < history.size(); i++) {
                var entry = history.get(i);
                if (!entry.sensitive() && SensitiveDetector.suspect(entry.getContent(), settings.privacy())) {
                    history.set(i, Vault.protect(entry, repository != null && settings.privacy().saveSensitive()));
                }
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            // Never publish unreviewed entries or synchronize partial results to disk.
            history.clear();
            throw failure;
        }
    }

    private boolean expire() {
        int days = settings.privacy().retentionDays();
        if (days == 0) return false;
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        return history.removeIf(entry -> entry.getTimestamp().isBefore(cutoff));
    }

    private void enforceLimits() {
        expire();
        long bytes = 0;
        var iterator = history.iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            bytes += entry.imageBytes();
            if (entry.imageBytes() > 0 && bytes > ClipboardContent.IMAGE_BUDGET) iterator.remove();
        }
        if (history.size() > settings.maxHistory()) history.subList(settings.maxHistory(), history.size()).clear();
        if (history.isEmpty() || history.getFirst().getId() != lastId) lastFingerprint = null;
    }

    @FunctionalInterface
    private interface Update {
        boolean apply() throws SQLException, IOException;
    }

    private void submit(Update change) {
        worker.execute(() -> update(change));
    }

    private void update(Update change) {
        try {
            if (!change.apply()) return;
            enforceLimits();
            if (repository != null) repository.synchronize(history, settings.privacy());
        } catch (SQLException | IOException | RuntimeException | LinkageError failure) {
            fallback("Encrypted history is unavailable. ClipRetrace switched to session-only history. "
                    + "Previous data may still be on disk, including any unmigrated history. "
                    + "Retry in Settings → Privacy & Security.");
        }
        if (sealed) {
            try {
                // Commit new captures to encrypted storage before dropping their in-memory plaintext.
                Vault.conceal(history);
            } catch (IOException | RuntimeException | LinkageError failure) {
                history.removeIf(e -> !e.sensitive() && e.locked() == null);
                fallback("Could not protect locked history. Unprotected session entries were discarded. "
                        + "Disk writes stopped. Previously saved history may remain on disk.");
            }
        }
        Snapshot snapshot = new Snapshot(lockRequested || sealed ? List.of() : List.copyOf(history),
                settings, warning, recovery);
        warning = null;
        SwingUtilities.invokeLater(() -> onUpdate.accept(snapshot));
    }

    private void fallback(String message) {
        closeRepository();
        recovery = DatabaseManager.exists();
        settings = settings.withPersistence(false);
        // A session-only fallback must not leave entries that will prompt Keychain again on Reveal.
        history.removeIf(e -> e.sensitive() && e.sealed().persistent());
        warning = message;
        try {
            settings.rememberStorage();
        } catch (BackingStoreException | SecurityException unavailable) {
            warning += " The choice could not be remembered.";
        }
    }

    private void closeRepository() {
        if (repository == null) return;
        try {
            repository.close();
        } catch (SQLException failure) {
            warning = "SQLite could not close cleanly. Saved history may remain on disk.";
        }
        repository = null;
    }

    @Override public void close() {
        worker.execute(this::closeRepository);
        worker.close();
    }
}
