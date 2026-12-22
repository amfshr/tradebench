package dev.amfshr.tradebench.marketdata.app;

/** The streams file refused at a collector's start (E10-T3). Never a parked key (B48): under the launcher, which checked
 * the file before starting the child, a refusal means the file changed underneath it — a restart on the back-off reads it
 * again. Its message names streams by id, never a key or a user (StreamCatalog), so it may be exported. */
final class StreamsRefusedException extends RuntimeException {

    StreamsRefusedException(String message) {
        super(message);
    }
}
