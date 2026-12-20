package dev.amfshr.tradebench.marketdata.supervise;

/**
 * What the {@link Supervisor} drives to recover the stream — the one seam between the resilience
 * decision logic and the real session/stream machinery. Faked in the Supervisor's scenario tests;
 * {@link IgStreamControl} wires it to {@code IgSessionManager} + {@code IgStreamClient}. All
 * three remedies are per-item below the connection, so they compose with multi-user later
 * (backlog B1) without change. None of them throws: a remedy that fails leaves the stream down
 * for the Supervisor's backoff ladder to escalate.
 */
public interface StreamControl {

    /** How a rebuild ended: a connection is up (and will report its own statuses); no connection
     * came up (the sweep asks again, paced); or the broker rejected the configuration (give up). */
    enum Outcome { CONNECTED, FAILED, FATAL }

    /** The live connection's generation — bumped as each connection is superseded, so an
     * observation can be told from a dead connection's last words (E1-T10 #11). */
    int generation();

    /** The session-shaped remedy: close the stream, re-establish the session, reconnect, and
     * resubscribe the (non-quarantined) markets. {@link Outcome#FATAL} only when recovery is
     * pointless — the broker rejected the configuration itself (credentials, account) — so the
     * ladder stops at once rather than hammering a lockout; {@link Outcome#FAILED} when the attempt
     * merely failed, leaving the stream down for the ladder to continue; {@link Outcome#CONNECTED}
     * when a connection came up. */
    Outcome rebuild();

    /** The market-shaped remedy: re-subscribe one market's pair in place, leaving the others
     * (and the connection) untouched — surgical recovery via the increment-1 handles (§3.5). */
    void resubscribe(String epic);

    /** The isolation remedy: unsubscribe one market's pair and leave it off (no resubscribe) — a
     * provably market-shaped failure must not keep wobbling a healthy session (§3.5). Returns
     * {@code false} if the unsubscribe itself was refused, which would double-deliver every update
     * and so forces a whole-session rebuild. */
    boolean quarantine(String epic);

    /** The quarantine lifted (E10-T4, R7): the market's pair subscribed afresh on the live connection, and in every
     * later connect; with no connection up, the next connect subscribes it. */
    void release(String epic);

    /** A market added on the running key (E10-T4): its pair subscribed on the live connection, the others untouched;
     * with no connection up, the next connect subscribes it. */
    void add(String epic);

    /** A market removed from the running key (E10-T4): its pair unsubscribed and never subscribed again. Returns
     * {@code false} if the unsubscribe was refused — the pair would keep streaming, so a whole-session rebuild, which
     * subscribes only the markets kept, must follow. */
    boolean remove(String epic);
}
