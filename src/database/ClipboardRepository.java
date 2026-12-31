package database;

import config.PrivacySettings;
import model.ClipboardEntry;
import security.NativePrivacy;
import security.Vault;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

/** Only IDs and authenticated ciphertext reach SQLite. Used by one history worker. */
public final class ClipboardRepository implements AutoCloseable {
    private final Connection connection;
    private final Vault vault;
    // Never keep ordinary clipboard data alive through this bookkeeping map while the window is locked.
    private final Map<Long, Format> stored = new HashMap<>();
    private enum Format { ORDINARY, LEGACY, PROTECTED }
    private boolean envelopeStored;

    private static Format format(ClipboardEntry entry) {
        if (!entry.sensitive()) return Format.ORDINARY;
        return entry.sealed().legacy() ? Format.LEGACY : Format.PROTECTED;
    }
    private int authenticationFlags = -1;

    public ClipboardRepository(PrivacySettings privacy) throws SQLException, IOException {
        this(DatabaseManager.DATABASE, privacy);
    }

    ClipboardRepository(Path path, PrivacySettings privacy) throws SQLException, IOException {
        // On first use, a Keychain denial must not create even an empty history database.
        Vault opened = java.nio.file.Files.notExists(path) ? new Vault(true) : null;
        try {
            connection = DatabaseManager.open(path);
        } catch (SQLException | IOException | RuntimeException | LinkageError failure) {
            if (opened != null) opened.close();
            throw failure;
        }
        try (var statement = connection.createStatement()) {
            if (DatabaseManager.hasTable(connection, "history")) throw new IOException("Migration required");
            boolean fresh = !DatabaseManager.hasTable(connection, "encrypted_history");
            if (opened == null) opened = new Vault(fresh);
            vault = opened;
            statement.execute("PRAGMA journal_mode = DELETE");
            statement.execute("PRAGMA synchronous = FULL");
            connection.setAutoCommit(false);
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS encrypted_history "
                    + "(id INTEGER PRIMARY KEY, payload BLOB NOT NULL)");
            statement.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS history_nonce "
                    + "ON encrypted_history(substr(payload,1,12))");
            // Row zero is authenticated separately. Never trust a missing policy in an existing DB.
            if (!fresh) {
                try (var row = statement.executeQuery("SELECT payload FROM encrypted_history WHERE id=0")) {
                    if (!row.next()) throw new IOException("Missing authentication policy");
                    authenticationFlags = vault.readPolicy(row.getBytes(1));
                }
                if ((authenticationFlags & ~privacy.authenticationFlags()) != 0 &&
                        !NativePrivacy.authenticate("Approve reduced protection for saved ClipRetrace history")) {
                    throw new IOException("Authentication required");
                }
            }
            // Only open the protected wrapping key once per encrypted storage session.
            try (var row = statement.executeQuery("SELECT payload FROM encrypted_history WHERE id=-1")) {
                envelopeStored = row.next();
                vault.openProtectedSession(envelopeStored ? row.getBytes(1) : null);
            }
            savePolicy(privacy);
            commit();
        } catch (SQLException | IOException | RuntimeException | LinkageError failure) {
            if (opened != null) opened.close();
            connection.close();
            throw failure;
        }
    }

    private void savePolicy(PrivacySettings privacy) throws SQLException, IOException {
        int flags = privacy.authenticationFlags();
        if (flags == authenticationFlags) return;
        write(0, vault.sealPolicy(flags));
        authenticationFlags = flags;
    }

    int verify() throws SQLException, IOException {
        int count = 0;
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT id,payload FROM encrypted_history WHERE id>0")) {
            while (rows.next()) {
                vault.decode(rows.getLong(1), rows.getBytes(2));
                count++;
            }
        }
        return count;
    }

    public List<ClipboardEntry> load() throws SQLException, IOException {
        var entries = new ArrayList<ClipboardEntry>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT id,payload FROM encrypted_history WHERE id>0 ORDER BY id DESC")) {
            while (rows.next()) {
                var entry = vault.decode(rows.getLong(1), rows.getBytes(2));
                entries.add(entry);
                stored.put(entry.getId(), format(entry));
            }
        }
        commit();
        return entries;
    }

    void insert(ClipboardEntry entry) throws SQLException, IOException {
        if (entry.getId() <= 0) throw new IOException("Invalid entry ID");
        // Commit the encrypted wrapping key and the first record using it in the same transaction.
        if (!envelopeStored && format(entry) == Format.PROTECTED) {
            write(-1, vault.sealEnvelope());
            envelopeStored = true;
        }
        write(entry.getId(), vault.encode(entry));
    }

    private void write(long id, byte[] payload) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO encrypted_history (id,payload) VALUES (?,?) "
                + "ON CONFLICT(id) DO UPDATE SET payload=excluded.payload")) {
            statement.setLong(1, id);
            statement.setBytes(2, payload);
            statement.executeUpdate();
        }
    }

    /** One transaction covers new entries, protection changes, expiration and deletions. */
    public void synchronize(List<ClipboardEntry> entries, PrivacySettings privacy) throws SQLException, IOException {
        savePolicy(privacy);
        Map<Long, Format> next = new HashMap<>();
        for (ClipboardEntry entry : entries) {
            if (entry.sensitive() && !entry.sealed().persistent()) continue;
            Format current = format(entry);
            next.put(entry.getId(), current);
            if (stored.get(entry.getId()) != current) insert(entry);
        }
        try (var statement = connection.prepareStatement("DELETE FROM encrypted_history WHERE id=?")) {
            for (long id : stored.keySet()) {
                if (!next.containsKey(id)) {
                    statement.setLong(1, id);
                    statement.executeUpdate();
                }
            }
            // Empty and ordinary-only histories have no protected key to unlock on the next launch.
            if (envelopeStored && !next.containsValue(Format.PROTECTED)) {
                statement.setLong(1, -1);
                statement.executeUpdate();
                envelopeStored = false;
            }
        }
        commit();
        stored.clear();
        stored.putAll(next);
    }

    void commit() throws SQLException {
        connection.commit();
    }

    @Override public void close() throws SQLException {
        vault.close();
        stored.clear();
        try (connection) {
            connection.rollback();
        }
    }
}
