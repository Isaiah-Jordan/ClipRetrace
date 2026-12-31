package database;

import config.PrivacySettings;
import model.ClipboardContent;
import model.ClipboardEntry;
import security.SensitiveDetector;
import security.Vault;
import util.PlatformUtils;
import util.ProjectLibraries;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Properties;

public final class DatabaseManager {
    static final Path DATABASE = PlatformUtils.APP_DIRECTORY.resolve("history.sqlite");

    private DatabaseManager() {}

    public static boolean exists() {
        return Files.exists(DATABASE, LinkOption.NOFOLLOW_LINKS);
    }

    static Connection open(Path path) throws SQLException, IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Invalid database path");
        Connection connection;
        try {
            Driver driver = ProjectLibraries.create("org.sqlite.JDBC", Driver.class);
            connection = driver.connect("jdbc:sqlite:" + path, new Properties());
        } catch (ReflectiveOperationException failure) {
            throw new SQLException("SQLite driver unavailable", failure);
        }
        try (var statement = connection.createStatement()) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            statement.execute("PRAGMA busy_timeout = 2000");
            statement.execute("PRAGMA temp_store = MEMORY");
            statement.execute("PRAGMA trusted_schema = OFF");
            statement.execute("PRAGMA secure_delete = ON");
            return connection;
        } catch (SQLException | IOException | RuntimeException failure) {
            connection.close();
            throw failure;
        }
    }

    static boolean hasTable(Connection connection, String table) throws SQLException {
        try (var query = connection.prepareStatement("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            query.setString(1, table);
            try (var result = query.executeQuery()) {
                return result.next();
            }
        }
    }

    /** The old DB is never updated, exported or renamed to a plaintext backup. */
    public static boolean migrate(PrivacySettings policy) throws IOException, SQLException {
        if (!exists()) return false;
        Path staging = null;
        try {
            int count = 0;
            try (Connection old = open(DATABASE); var statement = old.createStatement()) {
                statement.execute("PRAGMA query_only = ON");
                if (!hasTable(old, "history")) return false;
                if (hasTable(old, "encrypted_history")) throw new IOException("Ambiguous history format");
                boolean hasImages;
                try (var columns = statement.executeQuery(
                        "SELECT 1 FROM pragma_table_info('history') WHERE name='image_png'")) {
                    hasImages = columns.next();
                }
                staging = Files.createTempFile(PlatformUtils.APP_DIRECTORY, ".sealed-", ".sqlite");
                String sql = "SELECT id, content, captured_at, " + (hasImages ? "image_png" : "NULL")
                        + " FROM history ORDER BY id";
                try (var destination = new ClipboardRepository(staging, policy); var rows = statement.executeQuery(sql)) {
                    while (rows.next()) {
                        byte[] png = rows.getBytes(4);
                        ClipboardContent content = png == null ? new ClipboardContent(rows.getString(2))
                                : ClipboardContent.fromPng(png);
                        var entry = new ClipboardEntry(rows.getLong(1),
                                LocalDateTime.parse(rows.getString(3)), content, null);
                        // Preserve previously saved rows. New captures follow the opt-in saving policy.
                        if (SensitiveDetector.suspect(content, policy)) entry = Vault.protect(entry, true);
                        destination.insert(entry);
                        count++;
                    }
                    destination.commit();
                }
            }
            // Reopen with the Keychain key and authenticate every row before the atomic swap.
            try (var check = new ClipboardRepository(staging, policy)) {
                if (check.verify() != count) throw new IOException("Incomplete migration");
            }
            for (String suffix : new String[]{"-wal", "-journal", "-shm"}) {
                Path sidecar = DATABASE.resolveSibling(DATABASE.getFileName() + suffix);
                if (Files.exists(sidecar)) throw new IOException("Unresolved SQLite sidecar");
            }
            Files.move(staging, DATABASE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            if (staging != null) remove(staging);
        }
    }

    public static void removeSavedHistory() throws IOException {
        remove(DATABASE);
    }

    private static void remove(Path path) throws IOException {
        for (String suffix : new String[]{"", "-journal", "-wal", "-shm"}) {
            Files.deleteIfExists(path.resolveSibling(path.getFileName() + suffix));
        }
    }
}
