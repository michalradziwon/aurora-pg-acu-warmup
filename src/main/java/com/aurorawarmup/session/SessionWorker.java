package com.aurorawarmup.session;

import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.sql.TxnRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Borrows a {@link Connection} from the pool, runs the load-test query once,
 * returns the connection, and loops until {@link #requestStop()} is called.
 *
 * <p><strong>Lifecycle change in v0.2.9:</strong> previously each worker held
 * one dedicated {@link Connection} for its entire life; now connections come
 * from a shared {@link DataSource} (a {@code HikariDataSource} sized to the
 * orchestrator's current target). This makes the count of in-use DB
 * connections strictly equal to the count of active workers — what the user
 * asked for in the v0.2.8 review ("if we are warming up with 8 parallel
 * sessions i do not want to use more than 8 connection").</p>
 *
 * <p>Cancellation: {@link #requestStop()} just sets a flag. The worker
 * finishes its current borrow + query naturally and exits. There is no
 * mid-flight query cancellation — for a load-test workload of short queries
 * this is fine; for long queries a worker may take {@code shrinkJoinTimeout}
 * seconds to terminate, in which case it is counted as orphaned by the
 * pool.</p>
 *
 * <p>Catches AWS Advanced JDBC Wrapper failover signals by class-name suffix
 * (no compile-time wrapper dependency) — {@code FailoverSuccess*} continues
 * the loop; {@code FailoverFailed*} stops the worker.</p>
 */
public final class SessionWorker implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(SessionWorker.class);
    private static final long ERROR_BACKOFF_MS = 100;
    /** Synchronous abort executor — Connection.abort() spec requires one for cleanup tasks. */
    private static final Executor ABORT_EXECUTOR = Runnable::run;

    private final int id;
    private final DataSource dataSource;
    private final String sql;
    private final TxnRunner txn;
    private final LatencyHistogram latency;
    private final Counters counters;
    private final Sleeper sleeper;
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    /**
     * The connection currently borrowed by this worker, or null when between
     * iterations. Volatile so {@link #requestStop()} (called from another thread)
     * can read the latest value and call {@link Connection#abort(Executor)} to
     * forcibly cancel the in-flight query.
     */
    private volatile Connection currentConnection;

    public SessionWorker(int id, DataSource dataSource, String sql, TxnRunner txn,
                         LatencyHistogram latency, Counters counters) {
        this(id, dataSource, sql, txn, latency, counters, Thread::sleep);
    }

    public SessionWorker(int id, DataSource dataSource, String sql, TxnRunner txn,
                         LatencyHistogram latency, Counters counters, Sleeper sleeper) {
        this.id = id;
        this.dataSource = dataSource;
        this.sql = sql;
        this.txn = txn;
        this.latency = latency;
        this.counters = counters;
        this.sleeper = sleeper;
    }

    @Override
    public void run() {
        while (!stopped.get()) {
            long t0 = System.nanoTime();
            try (Connection conn = dataSource.getConnection()) {
                currentConnection = conn;
                try {
                    txn.runOnce(conn, sql);
                    long micros = (System.nanoTime() - t0) / 1000;
                    // Defensive: latency.recordMicros now clamps overflows but
                    // catch-all here belts the suspenders so a future regression in
                    // any new metric can't silently kill the worker thread (which
                    // was the v0.2.7 production bug).
                    try { latency.recordMicros(micros); }
                    catch (Throwable t) {
                        LOG.debug("worker {} latency record failed: {}: {}", id, t.getClass().getSimpleName(), t.getMessage());
                    }
                    counters.completed.incrementAndGet();
                } finally {
                    currentConnection = null;
                }
            } catch (SQLException e) {
                if (stopped.get()) return;
                if (isFailoverSuccess(e)) {
                    LOG.info("worker {} caught failover-success: {}", id, e.getMessage());
                    counters.failoverRecovered.incrementAndGet();
                    continue;
                }
                if (isFailoverFailed(e)) {
                    LOG.warn("worker {} caught failover-failed; stopping: {}", id, e.getMessage());
                    counters.failoverFailed.incrementAndGet();
                    stopped.set(true);
                    return;
                }
                counters.failed.incrementAndGet();
                try { sleeper.sleep(ERROR_BACKOFF_MS); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    /**
     * Signal the worker to exit AND forcibly cancel any in-flight query via
     * {@link Connection#abort(Executor)}. Without abort, a worker stuck in a
     * 15-second query would not exit until that query naturally completes —
     * scaling that across 128 workers turns Ctrl-C into a 10-minute wait.
     *
     * <p>Safe to call from any thread (the borrowed-connection field is
     * volatile). No-op if the worker is between iterations (no active borrow).</p>
     */
    public void requestStop() {
        stopped.set(true);
        Connection c = currentConnection;
        if (c == null) return;
        try {
            c.abort(ABORT_EXECUTOR);
        } catch (SQLException e) {
            LOG.debug("worker {} abort() failed: {}: {}", id, e.getClass().getSimpleName(), e.getMessage());
        } catch (UnsupportedOperationException e) {
            // Some legacy drivers don't implement abort. Fall back to silent stop.
            LOG.debug("worker {} driver does not support Connection.abort", id);
        }
    }

    public int id() { return id; }
    public boolean isStopped() { return stopped.get(); }

    static boolean isFailoverSuccess(SQLException e) {
        return e.getClass().getSimpleName().contains("FailoverSuccess");
    }

    static boolean isFailoverFailed(SQLException e) {
        return e.getClass().getSimpleName().contains("FailoverFailed");
    }

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    public static final class Counters {
        public final AtomicLong completed = new AtomicLong();
        public final AtomicLong failed = new AtomicLong();
        public final AtomicLong failoverRecovered = new AtomicLong();
        public final AtomicLong failoverFailed = new AtomicLong();
    }
}
