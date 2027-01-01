package dev.amfshr.tradebench.marketdata.capture;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.marketdata.events.BestEffortEventLog;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;

/** Malformed wire updates as {@code malformed_update} events: each field value cut to a bound, and a market's events
 * capped a UTC day. The pump thread's alone. */
final class MalformedUpdates {

    /** A malformed update's field values are kept to this many characters (E10-T1). */
    static final int MALFORMED_VALUE_CHARS = 64;
    /** At most this many malformed-update events a market a UTC day; the rest are only counted (E10-T1). */
    static final int MALFORMED_EVENTS_A_DAY = 100;

    private final BestEffortEventLog events;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, Integer> malformedToday = new HashMap<>(); // the pump thread's alone
    private @Nullable LocalDate malformedDay;

    MalformedUpdates(BestEffortEventLog events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    // Values cut at the bound; a market's day stops at the cap, its last event saying so — the counter still counts every one.
    void record(Buffers.Malformed update) {
        Instant now = clock.wallInstant();
        LocalDate day = LocalDate.ofInstant(now, ZoneOffset.UTC);
        if (!day.equals(malformedDay)) {
            malformedDay = day;
            malformedToday.clear();
        }
        int seen = malformedToday.merge(update.epic(), 1, Integer::sum);
        if (seen > MALFORMED_EVENTS_A_DAY) {
            return;
        }
        ObjectNode detail = mapper.createObjectNode();
        detail.put("subscription", update.subscription());
        ObjectNode fields = detail.putObject("fields");
        boolean truncated = false;
        for (Map.Entry<String, @Nullable String> field : update.fields().entrySet()) {
            String value = field.getValue();
            if (value != null && value.length() > MALFORMED_VALUE_CHARS) {
                value = value.substring(0, MALFORMED_VALUE_CHARS);
                truncated = true;
            }
            fields.put(field.getKey(), value);
        }
        if (truncated) {
            detail.put("truncated", true);
        }
        if (seen == MALFORMED_EVENTS_A_DAY) {
            detail.put("capReached", true);
        }
        events.write(ServiceEvent.of(EventType.MALFORMED_UPDATE, now).forEpic(update.epic()).withDetail(detail));
    }
}
