package dev.amfshr.tradebench.marketdata.store;

import java.time.Duration;
import java.util.Deque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import dev.amfshr.tradebench.marketdata.events.ServiceEvent;

/**
 * Tier-2 writes off the sweep thread (D29 (3)): events go onto a bounded queue and one writer
 * hands them to the real log, so a sweep never waits on Postgres. A full queue refuses the
 * event — the caller counts the drop as it counts any failed write — and a write the real log
 * refuses is counted here and dropped, never retried: a breadcrumb. The exception is a row the heal
 * reads as coverage truth ({@link dev.amfshr.tradebench.marketdata.events.EventType#coverageTruth()}, B34):
 * held and retried every turn until the log takes it — only a shutdown into a dead database, or a
 * queue already full when it is written (a long outage), loses one. The writer thread runs {@link #run()}; the scenario harness calls {@link #drainOnce()} in its
 * place.
 */
public final class QueuedEventLog implements EventLog, Runnable {

    private static final Duration POLL = Duration.ofMillis(250);

    private final EventLog delegate;
    private final int capacity;
    private final BlockingQueue<ServiceEvent> queue;
    private final Deque<ServiceEvent> held = new ConcurrentLinkedDeque<>();
    private final AtomicLong writeFailures = new AtomicLong();
    private volatile boolean running = true;

    public QueuedEventLog(EventLog delegate, int capacity) {
        this.delegate = delegate;
        this.capacity = capacity;
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    @Override
    public void write(ServiceEvent event) {
        if (!queue.offer(event)) {
            throw new IllegalStateException("event queue full at " + capacity + " — dropping " + event.type());
        }
    }

    /** The writer's turn: every queued event handed on, in order; one the log refuses is counted
     * and dropped. Returns how many were handed on. */
    public int drainOnce() {
        retryHeld();
        int handedOn = 0;
        ServiceEvent event;
        while ((event = queue.poll()) != null) {
            hand(event);
            handedOn++;
        }
        return handedOn;
    }

    /** The shutdown's drain: hands on until one is refused, then counts the rest as dropped — a
     * dead database must not hold the exit for five seconds an event. */
    public int drainRemainder() {
        retryHeld();
        int handedOn = 0;
        ServiceEvent event;
        while ((event = queue.poll()) != null) {
            if (!deliver(event)) {
                writeFailures.addAndGet(queue.size());
                queue.clear();
                return handedOn;
            }
            handedOn++;
        }
        return handedOn;
    }

    @Override
    public void run() {
        try {
            while (running) {
                ServiceEvent event = queue.poll(POLL.toMillis(), TimeUnit.MILLISECONDS);
                if (event != null) {
                    hand(event);
                }
                drainOnce(); // the held rows' retry, each turn, whether anything new came or not
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Stop the writer after its current poll; whatever is still queued is for {@link #drainOnce()}. */
    public void stop() {
        running = false;
    }

    public int queued() {
        return queue.size() + held.size();
    }

    /** Events the real log refused, each counted once — dropped, or for a coverage-truth row held and retried; loud in
     * the heartbeat either way. */
    public long writeFailures() {
        return writeFailures.get();
    }

    private void hand(ServiceEvent event) {
        if (!deliver(event) && event.type().coverageTruth()) {
            held.addLast(event);
        }
    }

    /** The held rows, oldest first, until the log refuses one again — counted once, when first refused. */
    private void retryHeld() {
        ServiceEvent first;
        while ((first = held.peekFirst()) != null) {
            try {
                delegate.write(first);
            } catch (RuntimeException e) {
                return;
            }
            held.pollFirst();
        }
    }

    private boolean deliver(ServiceEvent event) {
        try {
            delegate.write(event);
            return true;
        } catch (RuntimeException e) {
            writeFailures.incrementAndGet();
            return false;
        }
    }
}
