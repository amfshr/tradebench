package dev.amfshr.tradebench.marketdata.belt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.ig.session.IgSession;
import dev.amfshr.tradebench.ig.session.IgSessions;
import dev.amfshr.tradebench.ig.session.IgTokens;
import dev.amfshr.tradebench.ig.stream.FakeStreamTransport;
import dev.amfshr.tradebench.ig.stream.IgStreamClient;
import dev.amfshr.tradebench.ig.stream.SealedBarUpdate;
import dev.amfshr.tradebench.ig.stream.StreamEvents;
import dev.amfshr.tradebench.ig.stream.StreamTransport;
import dev.amfshr.tradebench.ig.stream.TickUpdate;

/** Which connection's callbacks reach the observer, through {@link IgStreamControl}: only the live one's, each
 * naming its generation. */
class GenerationGateTest {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final String DAX_CHART = "CHART:" + DAX + ":1MINUTE";

    private final FakeStreamTransport fake = new FakeStreamTransport();
    private final List<String> heard = new ArrayList<>();
    private final List<String> log = new ArrayList<>();
    private final IgStreamControl control = new IgStreamControl(new Sessions(), new IgStreamClient(fake), NO_EVENTS,
            List.of(DAX), log::add, duration -> { }, Duration.ofSeconds(30), () -> 0L, Duration.ofMinutes(10));

    @Test
    void aSupersededConnectionsListenersAreSilent() {
        control.bind(observer());
        assertEquals(StreamControl.Outcome.CONNECTED, control.rebuild());
        FakeStreamTransport.FakeConnection old = fake.last();
        assertEquals(StreamControl.Outcome.CONNECTED, control.rebuild());

        speak(old);
        assertEquals(List.of(), heard, "every callback of the superseded connection is dropped");

        speak(fake.last());
        int live = control.generation();
        assertEquals(List.of(live + " status", live + " error 31", live + " subscribed " + DAX + " PRICE",
                live + " rejected " + DAX + " CHART 21"), heard, "the live connection's, each with its generation");
    }

    @Test
    void aHalfBuiltConnectionIsSuperseded() {
        control.bind(observer());
        fake.failSubscribeOf.add(DAX_CHART);
        assertEquals(StreamControl.Outcome.FAILED, control.rebuild());

        fake.last().listener.onStatusChange("DISCONNECTED");
        assertEquals(List.of(), heard, "the closed half-built connection's farewell is nobody's");
    }

    @Test
    void usingItUnboundThrows() {
        IllegalStateException unbound = assertThrows(IllegalStateException.class, control::start);
        assertEquals("IgStreamControl used before bind(observer)", unbound.getMessage());

        assertEquals(StreamControl.Outcome.FAILED, control.rebuild(), "a rebuild fails as any rebuild failure does");
        assertTrue(fake.connections.isEmpty(), "no connection is opened for nobody");
        assertEquals("WARN rebuild failed — stream left down for the backoff ladder: "
                + "java.lang.IllegalStateException: IgStreamControl used before bind(observer)", log.getLast());
    }

    private static void speak(FakeStreamTransport.FakeConnection connection) {
        connection.listener.onStatusChange("CONNECTED:WS-STREAMING");
        connection.listener.onServerError(31, "gone");
        List<StreamTransport.StateListener> legs = connection.stateListeners;
        legs.get(0).onSubscribed();
        legs.get(1).onSubscriptionError(21, "nope");
    }

    private StreamObserver observer() {
        return new StreamObserver() {
            @Override
            public void onStatusChange(int generation, String status) {
                heard.add(generation + " status");
            }

            @Override
            public void onServerError(int generation, int code, String message) {
                heard.add(generation + " error " + code);
            }

            @Override
            public void onSubscribed(int generation, String epic, WitnessQuarantine.Kind kind) {
                heard.add(generation + " subscribed " + epic + " " + kind);
            }

            @Override
            public void onSubscriptionError(int generation, String epic, WitnessQuarantine.Kind kind, int code,
                    String message) {
                heard.add(generation + " rejected " + epic + " " + kind + " " + code);
            }
        };
    }

    private static final class Sessions implements IgSessions {
        @Override
        public IgSession current() {
            return session();
        }

        @Override
        public IgSession afterFailure() {
            return session();
        }

        private static IgSession session() {
            return new IgSession(new IgTokens("cst", "xst"), "AB12CE", "https://demo-apd.marketdatasystems.com",
                    List.of());
        }
    }

    private static final StreamEvents NO_EVENTS = new StreamEvents() {
        @Override
        public void onTick(TickUpdate tick) {
        }

        @Override
        public void onSealedBar(SealedBarUpdate bar) {
        }

        @Override
        public void onMalformed(String epic, String itemName, Map<String, @Nullable String> fields) {
        }
    };
}
