package tiameds.com.tiameds.dto.lab;

/**
 * @param aadhaarNumber required when the details are first added; blank on an update keeps the stored number
 */
public record PregnancyIdentityRequest(String aadhaarNumber) {

    // The number must never reach a log line, e.g. through framework debug logging of request bodies
    @Override
    public String toString() {
        return "PregnancyIdentityRequest[aadhaarNumber=***]";
    }
}
