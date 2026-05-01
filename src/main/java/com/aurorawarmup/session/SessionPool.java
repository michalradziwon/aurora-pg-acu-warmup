package com.aurorawarmup.session;

import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.sql.TxnRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

/**
 * Dynamic-size pool of {@link SessionWorker}s. The orchestrator drives the
 * warmup state machine via repeated {@link #setTargetSize(int)} calls; each
 * call resizes the underlying connection pool (via the injected resize
 * callback) and grows/shrinks the active worker count to match.
 *
 * <p>Test seam: SessionPool takes a {@link DataSource} (workers borrow from
 * it) and an {@link IntConsumer} that resizes the pool. Production wires
 * these to a {@link JdbcPool} (HikariCP). Tests pass a mock {@code DataSource}
 * and a no-op resize callback.</p>
 *
 * <p>Thread-safety: {@code setTargetSize} and {@code close} are serialized by
 * an internal lock. Reads ({@code activeCount}) acquire the same lock.
 * The pool is owned by exactly one orchestrator thread in production.</p>
 *
 * <p>Shrink semantics: highest-id workers are removed first (newest spawned).
 * Each removed worker has {@link SessionWorker#requestStop()} called, which
 * sets the stop flag; the worker exits after its current borrow + query
 * completes naturally. The pool waits up to {@code shrinkJoinTimeout} for the
 * thread to terminate; if it doesn't (long-running query), the worker becomes
 * a daemon orphan and the pool moves on (counted in {@link #orphanedCount()}).</p>
 *
 * <p><strong>v0.2.9 behavior change:</strong> previously each worker held a
 * dedicated {@link java.sql.Connection} for its entire life. Now connections
 * come from a shared HikariCP pool sized to the current target. This makes
 * the count of live DB connections strictly equal to the worker count —
 * answering the user's "8 sessions == 8 RDS connections" question. (Modulo
 * AWS JDBC Wrapper monitoring overhead from {@code failover2} / {@code efm2},
 * which is per-host not per-borrow.)</p>
 */
public final class SessionPool implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(SessionPool.class);

    private final DataSource dataSource;
    private final IntConsumer poolResize;
    private final String sql;
    private final TxnRunner txn;
    private final LatencyHistogram latency;
    private final SessionWorker.Counters counters;
    private final Duration shrinkJoinTimeout;

    private final Object lock = new Object();
    private final Map<Integer, WorkerHandle> workers = new HashMap<>();
    private int nextId = 0;
    private boolean closed = false;
    private final AtomicInteger orphanedCount = new AtomicInteger(0);

    public SessionPool(DataSource dataSource, IntConsumer poolResize, String sql, TxnRunner txn,
                       LatencyHistogram latency, SessionWorker.Counters counters) {
        this(dataSource, poolResize, sql, txn, latency, counters, Duration.ofSeconds(5));
    }

    public SessionPool(DataSource dataSource, IntConsumer poolResize, String sql, TxnRunner txn,
                       LatencyHistogram latency, SessionWorker.Counters counters,
                       Duration shrinkJoinTimeout) {
        this.dataSource = dataSource;
        this.poolResize = poolResize;
        this.sql = sql;
        this.txn = txn;
        this.latency = latency;
        this.counters = counters;
        this.shrinkJoinTimeout = shrinkJoinTimeout;
    }

    public void setTargetSize(int target) {
        if (target < 0) throw new IllegalArgumentException("target must be >= 0, got " + target);
        synchronized (lock) {
            if (closed) return;     // idempotent — see closeIsIdempotent / setTargetSizeOnClosedPoolIsNoOp
            int current = workers.size();
            if (target == current) return;
            if (target > current) {
                LOG.info("pool grow {} -> {}", current, target);
                poolResize.accept(target);    // grow pool first so new workers don't block on borrow
                grow(target - current);
            } else {
                LOG.info("pool shrink {} -> {}", current, target);
                shrink(current - target);     // stop workers first so pool resize can free idle conns
                poolResize.accept(target);
            }
        }
    }

    public int activeCount() {
        synchronized (lock) { return workers.size(); }
    }

    /**
     * Number of workers that did not terminate within {@code shrinkJoinTimeout}
     * during a shrink. Their threads are still daemon-running (typically waiting
     * on a long in-flight query) but the pool has already proceeded. Surfaced
     * in {@code summary.json} so a real leak is visible post-mortem.
     */
    public int orphanedCount() { return orphanedCount.get(); }

    public SessionWorker.Counters counters() { return counters; }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            shrink(workers.size());
            // Note: SessionPool does NOT close the underlying JDBC pool — that
            // belongs to the caller (RunCommand owns the JdbcPool lifecycle).
        }
    }

    private void grow(int n) {
        for (int i = 0; i < n; i++) {
            int id = nextId++;
            SessionWorker w = new SessionWorker(id, dataSource, sql, txn, latency, counters);
            Thread t = new Thread(w, "session-worker-" + id);
            t.setDaemon(true);
            workers.put(id, new WorkerHandle(id, w, t));
            t.start();
        }
    }

    private void shrink(int n) {
        List<Integer> ids = new ArrayList<>(workers.keySet());
        ids.sort(Collections.reverseOrder());
        int toRemove = Math.min(n, ids.size());
        List<WorkerHandle> removed = new ArrayList<>(toRemove);
        for (int i = 0; i < toRemove; i++) {
            removed.add(workers.remove(ids.get(i)));
        }
        if (removed.isEmpty()) return;

        // Phase 1: signal ALL workers in parallel. Connection.abort() inside
        // requestStop() forcibly cancels in-flight queries, so the workers
        // exit fast — without it, 128 workers stuck in 15s queries took 10+
        // minutes to drain, making Ctrl-C feel unresponsive.
        long signalStart = System.nanoTime();
        for (WorkerHandle h : removed) h.worker().requestStop();

        // Phase 2: join with a SINGLE wall-clock deadline shared across all
        // workers, not a per-worker timeout. Sequential per-worker join would
        // give worst-case (workers × shrinkJoinTimeout); the deadline approach
        // bounds the total at exactly shrinkJoinTimeout.
        long deadlineNanos = signalStart + shrinkJoinTimeout.toNanos();
        for (WorkerHandle h : removed) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            long remainingMs = Math.max(1, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remainingNanos));
            try { h.thread().join(remainingMs); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (h.thread().isAlive()) {
                int total = orphanedCount.incrementAndGet();
                LOG.warn("worker {} did not terminate within {} (parallel shrink budget); orphaning (total orphans={})",
                        h.id(), shrinkJoinTimeout, total);
            }
        }
        long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - signalStart);
        LOG.info("shrink: {} workers signaled + joined in {}ms (orphans this batch: {} of {})",
                removed.size(), elapsedMs,
                (int) removed.stream().filter(h -> h.thread().isAlive()).count(),
                removed.size());
    }

    private record WorkerHandle(int id, SessionWorker worker, Thread thread) {}
}
