package security;

import java.nio.file.Path;

/** In-process macOS APIs. Never pass clipboard contents or keys through commands or files. */
public final class NativePrivacy {
    private static final boolean AVAILABLE = load();

    private NativePrivacy() {}

    private static boolean load() {
        try {
            String source = System.getProperty("jdk.launcher.sourcefile");
            Path directory;
            if (source != null) {
                directory = Path.of(source).toAbsolutePath().getParent().resolve("../build");
            } else {
                Path location = Path.of(NativePrivacy.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                directory = location.toString().endsWith(".jar") ? location.getParent() : location.resolve("../build");
            }
            System.load(directory.resolve("libClipPrivacy.dylib").normalize().toString());
            return true;
        } catch (Exception | LinkageError unavailable) {
            return false;
        }
    }

    public static boolean available() { return AVAILABLE; }
    public static boolean authenticate(String reason) {
        return AVAILABLE && verify(reason);
    }

    private static native boolean verify(String reason);
    public static native boolean initializePolicy(int flags);
    public static native boolean approvePolicy(int flags);
    public static native boolean commitPolicy(int flags);
    public static native void revokeAccess(boolean lock);
    public static native boolean unlockHistory();
    static native byte[] storageKey(boolean create);
    static native boolean openVault(byte[] envelope);
    static native byte[] vaultEnvelope();
    static native void closeVault();
    static native byte[] wrapKey(byte[] key, boolean persistent, boolean lockedHistory);
    static native byte[] unwrapKey(byte[] wrapped, boolean persistent, boolean copying, boolean lockedHistory)
            throws Vault.KeyUnavailableException;
    public static native long changeCount();
    public static native boolean publish(String text, byte[] png, boolean sensitive);
    public static native String[] activeApp();
    public static native long foregroundStamp();
    public static native boolean finderActive();
    public static native String readText(int limit) throws model.ClipboardContent.TextTooLargeException;
    public static native String[] pasteboardInfo(boolean identify);
    public static native byte[] appIcon(String bundleId);
    public static native String bundleId(String applicationPath);
    public static native String recognize(byte[] png);
}
