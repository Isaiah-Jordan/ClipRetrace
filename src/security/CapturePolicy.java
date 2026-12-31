package security;

import config.PrivacySettings;
import model.SourceApp;

import java.io.IOException;

/** Never use a clipboard-provided source identifier alone to authorize reading a file. */
public record CapturePolicy(String source, String name, boolean marked, boolean finder, long stamp) {
    private static final String FINDER = "com.apple.finder";

    public static CapturePolicy inspect(PrivacySettings privacy, long previous, long current) throws IOException {
        boolean strict = !privacy.exclusions().isEmpty();
        boolean stable = current != 0 && current == previous;
        if (strict && !stable) return null;
        boolean identify = privacy.identifyApps() || privacy.finderFiles();
        String[] app = identify ? NativePrivacy.activeApp() : null;
        String active = app == null ? null : app[0];
        if (privacy.excludes(active) || (strict && active == null)) return null;
        String[] info = NativePrivacy.pasteboardInfo(identify);
        if (info == null) throw new IOException("Pasteboard metadata unavailable");
        String declared = info[0];
        boolean conflict = declared != null && (!declared.matches("[A-Za-z0-9_.-]{1,255}")
                || !declared.equalsIgnoreCase(active));
        if (privacy.excludes(declared) || (strict && conflict)) return null;
        if (info[1] != null && !privacy.saveSensitive()) return null;
        boolean finder = privacy.finderFiles() && stable && !conflict && FINDER.equalsIgnoreCase(active)
                && NativePrivacy.finderActive();
        String source = !privacy.identifyApps() ? null : declared == null ? active : declared;
        String name = active != null && active.equalsIgnoreCase(source) ? app[1] : null;
        return new CapturePolicy(source, name, info[1] != null, finder, strict || finder ? current : 0);
    }

    public boolean stillAllowed() {
        return (stamp == 0 || stamp == NativePrivacy.foregroundStamp()) && (!finder || NativePrivacy.finderActive());
    }

    public SourceApp application() {
        return SourceApp.resolve(source, name);
    }
}
