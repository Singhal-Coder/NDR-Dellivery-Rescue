package com.dellivery.ndr.tms;

/** A TMS call that failed for good: a non-retryable response, or retries exhausted. */
public class TmsException extends RuntimeException {

    private final int status;
    private final int attempts;

    public TmsException(String message, int status, int attempts, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.attempts = attempts;
    }

    /** HTTP status of the last response, or 0 if there was none. */
    public int status() {
        return status;
    }

    public int attempts() {
        return attempts;
    }
}
