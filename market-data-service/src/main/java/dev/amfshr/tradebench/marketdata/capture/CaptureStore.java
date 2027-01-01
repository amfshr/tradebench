package dev.amfshr.tradebench.marketdata.capture;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.Tick;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;

/**
 * Where captured market data lands: the database ({@link PostgresStore}). Market
 * data only (decision #1) — service events and bar gaps go to the observability seams, never
 * here.
 */
public interface CaptureStore extends AutoCloseable {

    void write(Bar1m bar);

    void write(Tick tick);

    void flush();

    /** Re-establish the sink after a {@link PersistenceException#retryable() retryable} failure,
     * keeping everything not yet acknowledged (the pending tick batch; bars stay queued by the
     * pump). Throws {@link PersistenceException} while the sink is still unavailable — the pump
     * backs off and calls again. Returns true when the recovery itself landed held writes — proof
     * the database takes writes again — and false when it only reconnected, leaving the next write
     * to be the proof. A sink with nothing to re-establish does nothing and returns false. */
    boolean recover();

    @Override
    void close();
}
