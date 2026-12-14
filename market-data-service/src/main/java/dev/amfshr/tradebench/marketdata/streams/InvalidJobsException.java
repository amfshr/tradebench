package dev.amfshr.tradebench.marketdata.streams;

/** The jobs are refused, all of them — never half-applied (P9). The message names the job and the rule. */
public final class InvalidJobsException extends RuntimeException {

    public InvalidJobsException(String message) {
        super(message);
    }

    public InvalidJobsException(String message, Throwable cause) {
        super(message, cause);
    }
}
