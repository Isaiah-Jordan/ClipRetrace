package config;

import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/** Only preferences belong here. Clipboard text is never stored in Preferences. */
public record AppSettings(Appearance appearance, int maxHistory, boolean persistent, int intervalMs, PrivacySettings privacy) {
    public static final int MAX_ENTRIES = 5_000;
    public static final int MIN_INTERVAL = 100;
    public static final int MAX_INTERVAL = 60_000;

    public enum Appearance {
        SYSTEM("System"), LIGHT("Light"), DARK("Dark");

        private final String label;

        Appearance(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public static boolean needsWelcome() {
        return !Preferences.userRoot().node("ClipRetrace").getBoolean("storageConfirmed", false);
    }

    public static AppSettings load() {
        Preferences prefs = Preferences.userRoot().node("ClipRetrace");
        Appearance appearance;
        try {
            appearance = Appearance.valueOf(prefs.get("appearance", "SYSTEM"));
        } catch (IllegalArgumentException invalidValue) {
            appearance = Appearance.SYSTEM;
        }
        return new AppSettings(appearance,
                Math.clamp(prefs.getInt("maxHistory", 100), 1, MAX_ENTRIES),
                !needsWelcome() && prefs.getBoolean("persistent", false),
                Math.clamp(prefs.getInt("intervalMs", 500), MIN_INTERVAL, MAX_INTERVAL), PrivacySettings.load(prefs));
    }

    public AppSettings withPersistence(boolean enabled) {
        return new AppSettings(appearance, maxHistory, enabled, intervalMs,
                enabled ? privacy : privacy.withoutSensitiveSaving());
    }

    public void rememberStorage() throws BackingStoreException {
        Preferences prefs = Preferences.userRoot().node("ClipRetrace");
        prefs.putBoolean("persistent", persistent);
        if (!persistent) prefs.putBoolean("saveSensitive", false);
        prefs.putBoolean("storageConfirmed", true);
        prefs.flush();
    }

    public void save() throws BackingStoreException {
        Preferences prefs = Preferences.userRoot().node("ClipRetrace");
        prefs.put("appearance", appearance.name());
        prefs.putInt("maxHistory", maxHistory);
        prefs.putBoolean("persistent", persistent);
        prefs.putInt("intervalMs", intervalMs);
        privacy.save(prefs);
        prefs.putBoolean("storageConfirmed", true);
        prefs.flush();
    }
}
