package tiameds.com.tiameds.utils;

/**
 * Rule for a test's turn around time (TAT), stored as a number of seconds.
 * Null means "no TAT". The upper limit is 999:59:59, the largest value the UI allows.
 */
public final class TurnAroundTimeValidator {

    public static final int MIN_SECONDS = 0;
    public static final int MAX_SECONDS = 3_599_999;

    private TurnAroundTimeValidator() {
    }

    /** Returns an error message, or null when the value is acceptable. */
    public static String validate(Integer turnAroundSeconds) {
        if (turnAroundSeconds == null) {
            return null;
        }
        if (turnAroundSeconds < MIN_SECONDS || turnAroundSeconds > MAX_SECONDS) {
            return "turnAroundSeconds must be between " + MIN_SECONDS + " and " + MAX_SECONDS
                    + " seconds (999:59:59), or null for no turn around time";
        }
        return null;
    }
}
