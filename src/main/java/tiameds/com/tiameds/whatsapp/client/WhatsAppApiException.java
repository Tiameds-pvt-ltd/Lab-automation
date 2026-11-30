package tiameds.com.tiameds.whatsapp.client;

import com.fasterxml.jackson.core.JsonProcessingException;

import java.io.IOException;

/** A call to AWS (S3 / End User Messaging Social) failed. The message never contains patient data. */
public class WhatsAppApiException extends RuntimeException {

    private final int httpStatus;
    private final boolean retryable;

    public WhatsAppApiException(String message, int httpStatus) {
        super(message);
        this.httpStatus = httpStatus;
        this.retryable = isRetryableStatus(httpStatus);
    }

    /** Failure with an HTTP status from the remote side (retryable only for 5xx / throttling / request timeout). */
    public WhatsAppApiException(String message, int httpStatus, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.retryable = isRetryableStatus(httpStatus);
    }

    /** Failure without a response (retryable only when it looks like a network error or timeout). */
    public WhatsAppApiException(String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = -1;
        this.retryable = isNetworkFailure(cause);
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    /** True for transient failures only: 5xx, throttling (429), request timeout (408), network errors/timeouts. */
    public boolean isRetryable() {
        return retryable;
    }

    private static boolean isRetryableStatus(int status) {
        return status == 429 || status == 408 || status >= 500;
    }

    private static boolean isNetworkFailure(Throwable cause) {
        for (Throwable t = cause; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException) {
                return false;
            }
            // a malformed response body is not a network problem
            if (t instanceof JsonProcessingException) {
                return false;
            }
            if (t instanceof IOException) { // includes connect/read timeouts (HttpTimeoutException, SocketTimeoutException)
                return true;
            }
        }
        return false;
    }
}
