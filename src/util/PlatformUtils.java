package util;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;

public final class PlatformUtils {
    public static final Path APP_DIRECTORY = Path.of(System.getProperty("user.home"),
            "Library", "Application Support", "ClipRetrace");

    private PlatformUtils() {}

    public static void configureMac() {
        System.setProperty("apple.awt.application.name", "ClipRetrace");
        System.setProperty("apple.laf.useScreenMenuBar", "true");
        System.setProperty("apple.awt.application.appearance", "system");
        System.setProperty("apple.awt.enableTemplateImages", "true");
    }

    public static FileLock acquireInstanceLock() throws IOException {
        var permissions = PosixFilePermissions.fromString("rwx------");
        Files.createDirectories(APP_DIRECTORY, PosixFilePermissions.asFileAttribute(permissions));
        if (!Files.isDirectory(APP_DIRECTORY, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid application directory");
        }
        Files.setPosixFilePermissions(APP_DIRECTORY, permissions);

        // Keep the lock file in place. Deleting it can let two processes lock different inodes.
        FileChannel channel = FileChannel.open(APP_DIRECTORY.resolve("instance.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                channel.close();
            }
            return lock;
        } catch (IOException error) {
            channel.close();
            throw error;
        }
    }
}
