package dev.amfshr.tradebench.marketdata.events;

/** The rule every reader of a Lightstreamer connection status shares, so the belt and the heal never disagree. */
public final class ConnectionStatus {

    private ConnectionStatus() {
    }

    /** Whether data flows on {@code status}: every {@code CONNECTED:} substate except the {@code STREAM-SENSING}
     * handshake, so a polling fallback counts as streaming. */
    public static boolean isStreaming(String status) {
        return status.startsWith("CONNECTED:") && !status.endsWith("STREAM-SENSING");
    }
}
