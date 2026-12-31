package dev.amfshr.tradebench.marketdata.events;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ConnectionStatusTest {

    @ParameterizedTest
    @CsvSource({
            "CONNECTED:WS-STREAMING,   true,  the WebSocket stream",
            "CONNECTED:HTTP-POLLING,   true,  a polling fallback still delivers data",
            "CONNECTED:STREAM-SENSING, false, the handshake before data flows",
            "DISCONNECTED,             false, the client gave up",
            "DISCONNECTED:WILL-RETRY,  false, a retry substate",
            "STALLED,                  false, the server went quiet"
    })
    void streamingIsAConnectedSubstatePastSensing(String status, boolean streaming, String why) {
        assertEquals(streaming, ConnectionStatus.isStreaming(status), status + ": " + why);
    }
}
