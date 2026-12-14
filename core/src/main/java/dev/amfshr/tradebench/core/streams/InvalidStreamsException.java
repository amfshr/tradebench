package dev.amfshr.tradebench.core.streams;

/** The streams are refused, all of them — never half-applied (P9). The message names the stream and the rule. */
public final class InvalidStreamsException extends RuntimeException {

    public InvalidStreamsException(String message) {
        super(message);
    }
}
