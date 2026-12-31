package security;

import config.PrivacySettings;
import model.ClipboardContent;

import java.io.IOException;
import java.util.regex.Pattern;

/** Conservative local heuristics, never a guarantee that a string is safe. */
public final class SensitiveDetector {
    private static final Pattern MARKED = Pattern.compile(
            "(?i)\\b(confidential|strictly private|do not (share|distribute)|secret key|recovery phrase|seed phrase)\\b"
            + "|-----BEGIN [^-\\r\\n]{0,60}PRIVATE KEY-----"
            + "|(?:\\b|_)(password|passphrase|passwd|pwd|pin|otp|one[- ]time (code|password)|verification code"
            + "|api[-_ ]?key|client[-_ ]?secret|token|access[-_ ]?token|refresh[-_ ]?token|auth(?:orization)?"
            + "|secret|session[-_ ]?(?:id|token)|iban|swift|account|routing|credit card|debit card|cvv|cvc|ssn)"
            + "(?:[-_ ]?(?:number|no\\.?|#))?[\\s\\x22']{0,8}(?:[:=]|is\\b|[0-9]{3,})"
            + "|\\b(?:password|passphrase|api[-_ ]?key|personal access token|private key|bank account)\\b"
            + "|\\bbearer\\s+\\S{6,}|\\b(?:sk[-_]|pk_live_|gh[pousr]_|github_pat_|xox[baprs]-|AKIA|ASIA|AIza)"
            + "[A-Za-z0-9_+/=-]{8,}|\\beyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+"
            + "|\\b[A-Z]{2}\\d{2}(?:[ ]?[A-Z0-9]){11,30}\\b|\\b\\d{3}-\\d{2}-\\d{4}\\b"
            + "|(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)"
            + "|\\b(?:\\d{2}-){2}\\d{2}\\s+\\d{8}\\b|\\b\\d{9}\\s+\\d{6,17}\\b");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_+/=-]{20,}+");
    private static final Pattern CODE = Pattern.compile("[0-9]{4,12}");

    private SensitiveDetector() {}

    public static boolean suspect(ClipboardContent content, PrivacySettings policy) throws IOException {
        if (!content.isImage()) return policy.detect() && suspect(content.label());
        if (!policy.scanImages()) return false;
        String text = NativePrivacy.recognize(content.png());
        if (text == null) throw new IOException("Local recognition unavailable");
        return suspect(text) || text.lines().anyMatch(line -> password(line.strip()));
    }

    private static boolean suspect(String text) {
        if (MARKED.matcher(text).find() || password(text.strip())) return true;
        var tokens = TOKEN.matcher(text);
        while (tokens.find()) {
            boolean letter = false, digit = false;
            for (int i = tokens.start(); i < tokens.end(); i++) {
                letter |= Character.isLetter(text.charAt(i));
                digit |= Character.isDigit(text.charAt(i));
                if (letter && digit) return true;
            }
        }
        return false;
    }

    private static boolean password(String value) {
        if (CODE.matcher(value).matches()) return true;
        if (value.length() < 8 || value.length() > 256 || value.contains("://")) return false;
        boolean digit = false, upper = false, lower = false, symbol = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c)) return false;
            if (Character.isDigit(c)) digit = true;
            else if (Character.isUpperCase(c)) upper = true;
            else if (Character.isLowerCase(c)) lower = true;
            else symbol = true;
        }
        return (digit && (upper || lower) && (symbol || upper && lower || value.matches("[a-zA-Z]+[0-9]{3,}")))
                || upper && lower && symbol && !value.matches("[\\w.-]+\\.[a-zA-Z]{2,6}");
    }
}
