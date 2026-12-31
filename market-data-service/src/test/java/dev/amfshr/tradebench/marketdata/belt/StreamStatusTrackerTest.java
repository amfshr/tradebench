package dev.amfshr.tradebench.marketdata.belt;

import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.WILL_RETRY;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;

/** The order a status's events are recorded in, through the Supervisor that records them. */
class StreamStatusTrackerTest {

    @Test
    void statusRowThenDowngradeThenReconnect() {
        SupervisorRig rig = new SupervisorRig();
        rig.status(WILL_RETRY);
        rig.sweep();
        rig.advance(Duration.ofSeconds(30));
        rig.status("CONNECTED:HTTP-POLLING");
        rig.sweep();

        assertEquals(List.of(EventType.CONNECTION_STATUS, EventType.CONNECTION_STATUS, EventType.TRANSPORT_DOWNGRADED,
                        EventType.RECONNECT), rig.events.written.stream().map(ServiceEvent::type).toList(),
                "the raw status first, as it was said, then what it means: a resume onto polling is both");
    }
}
