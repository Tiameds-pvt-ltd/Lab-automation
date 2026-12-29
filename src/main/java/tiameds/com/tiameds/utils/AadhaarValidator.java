package tiameds.com.tiameds.utils;

import java.util.regex.Pattern;

/**
 * Format check for Aadhaar numbers: exactly 12 digits. No check-digit formula is applied, so it does not catch
 * a mistyped digit; staff should compare the number with the card.
 */
public final class AadhaarValidator {

    private static final Pattern FORMAT = Pattern.compile("[0-9]{12}");

    private AadhaarValidator() {
    }

    /** Removes the spaces / hyphens people type between the digit groups. */
    public static String normalize(String value) {
        return value == null ? "" : value.replaceAll("[\\s-]", "");
    }

    public static boolean isValid(String digits) {
        return digits != null && FORMAT.matcher(digits).matches();
    }
}
