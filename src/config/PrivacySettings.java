package config;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.prefs.Preferences;

/** Only policy and explicitly excluded bundle identifiers are saved in Preferences. */
public record PrivacySettings(boolean detect, boolean saveSensitive, boolean identifyApps,
        Set<String> exclusions, boolean scanImages, boolean finderFiles,
        boolean authOpen, boolean authReveal, boolean authCopy, boolean rememberReveal,
        int lockMinutes, boolean lockOnSleep, int hideSeconds, int retentionDays) {

    public PrivacySettings {
        exclusions = Set.copyOf(exclusions);
        if (!exclusions.isEmpty()) identifyApps = true;
    }

    public boolean excludes(String bundle) {
        return bundle != null && exclusions.contains(bundle.toLowerCase(Locale.ROOT));
    }

    public boolean hasAuthentication() {
        return authOpen || authReveal || authCopy;
    }

    public PrivacySettings withoutSensitiveSaving() {
        return new PrivacySettings(detect, false, identifyApps, exclusions, scanImages, finderFiles,
                authOpen, authReveal, authCopy, rememberReveal, lockMinutes, lockOnSleep, hideSeconds, retentionDays);
    }

    /** Stable bit assignments for the authenticated policy row in the encrypted database. */
    public int authenticationFlags() {
        return (authOpen ? 1 : 0) | (authReveal ? 2 : 0) | (authCopy ? 4 : 0)
                | (authReveal && !rememberReveal ? 8 : 0);
    }

    public boolean needsVerification(PrivacySettings next) {
        return authenticationFlags() != next.authenticationFlags()
                || (hasAuthentication() && (lockMinutes != next.lockMinutes
                || lockOnSleep != next.lockOnSleep || hideSeconds != next.hideSeconds));
    }

    static PrivacySettings load(Preferences prefs) {
        var excluded = new TreeSet<>(Arrays.asList(prefs.get("excludedApps", "").split("\n")));
        excluded.remove("");
        return new PrivacySettings(prefs.getBoolean("detectSensitive", true),
                prefs.getBoolean("saveSensitive", false), prefs.getBoolean("identifyApps", true),
                excluded, prefs.getBoolean("scanImages", false), prefs.getBoolean("finderFiles", false),
                prefs.getBoolean("authOpen", false), prefs.getBoolean("authReveal", false),
                prefs.getBoolean("authCopy", false), prefs.getBoolean("rememberReveal", true),
                Math.clamp(prefs.getInt("lockMinutes", 5), 0, 1440),
                prefs.getBoolean("lockOnSleep", true), Math.clamp(prefs.getInt("hideSeconds", 15), 3, 300),
                Math.clamp(prefs.getInt("retentionDays", 0), 0, 3650));
    }

    void save(Preferences prefs) {
        prefs.putBoolean("detectSensitive", detect);
        prefs.putBoolean("saveSensitive", saveSensitive);
        prefs.putBoolean("identifyApps", identifyApps);
        prefs.put("excludedApps", String.join("\n", new TreeSet<>(exclusions)));
        prefs.putBoolean("scanImages", scanImages);
        prefs.putBoolean("finderFiles", finderFiles);
        prefs.putBoolean("authOpen", authOpen);
        prefs.putBoolean("authReveal", authReveal);
        prefs.putBoolean("authCopy", authCopy);
        prefs.putBoolean("rememberReveal", rememberReveal);
        prefs.putInt("lockMinutes", lockMinutes);
        prefs.putBoolean("lockOnSleep", lockOnSleep);
        prefs.putInt("hideSeconds", hideSeconds);
        prefs.putInt("retentionDays", retentionDays);
    }
}
