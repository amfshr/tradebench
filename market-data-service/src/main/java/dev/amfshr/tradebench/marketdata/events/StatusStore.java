package dev.amfshr.tradebench.marketdata.events;

import java.util.List;

/**
 * UPSERTs the per-(instance, market) health rows (capture_status) — one row per market, latest
 * wins — in one round trip: one connection, however many markets, so a database that is down
 * costs the heartbeat one connection wait, not one per market. The rows given are the
 * instance's whole set: a market's row not among them — a market removed from the key —
 * is deleted, so a removed market never reads as a stale one.
 */
public interface StatusStore {

    void upsert(List<CaptureStatus> rows);
}
