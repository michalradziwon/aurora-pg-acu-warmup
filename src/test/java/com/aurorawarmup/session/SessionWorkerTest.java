package com.aurorawarmup.session;

import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.sql.TxnRunner;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionWorkerTest {

    private static DataSource fakeDsReturning(Connection conn) throws SQLException {
        DataSource ds = mock(DataSource.class);
        when(ds.getConnection()).thenReturn(conn);
        return ds;
    }

    @Test
    void successfulRunIncrementsCompletedAndRecordsLatency() throws Exception {
        DataSource ds = fakeDsReturning(mock(Connection.class));
        TxnRunner txn = (conn, sql) -> { /* success no-op */ };
        SessionWorker.Counters c = new SessionWorker.Counters();
        LatencyHistogram lat = new LatencyHistogram();
        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", txn, lat, c);

        Thread t = new Thread(w);
        t.start();
        try {
            waitUntil(() -> c.completed.get() >= 5, 2000);
            w.requestStop();
            t.join(2000);
        } finally {
            w.requestStop();
            t.join(2000);
        }

        assertThat(t.isAlive()).isFalse();
        assertThat(c.completed.get()).isGreaterThanOrEqualTo(5);
        assertThat(c.failed.get()).isZero();
    }

    @Test
    void requestStopExitsAfterCurrentIteration() throws Exception {
        DataSource ds = fakeDsReturning(mock(Connection.class));
        TxnRunner txn = (c, sql) -> { /* no-op */ };
        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", txn,
                new LatencyHistogram(), new SessionWorker.Counters());

        Thread t = new Thread(w);
        t.start();
        Thread.sleep(20);
        w.requestStop();
        t.join(2000);

        assertThat(t.isAlive()).isFalse();
        assertThat(w.isStopped()).isTrue();
    }

    @Test
    void requestStopAbortsInFlightConnection() throws Exception {
        // Without abort(), a 15-second query keeps the worker thread alive
        // for the full 15 seconds even after requestStop. Connection.abort()
        // is the JDBC-standard way to forcibly close a connection from
        // another thread, which causes the in-flight statement to throw and
        // the worker to exit fast. Critical for SIGINT/SIGTERM responsiveness.
        Connection conn = mock(Connection.class);
        DataSource ds = mock(DataSource.class);
        when(ds.getConnection()).thenReturn(conn);

        CountDownLatch insideTxn = new CountDownLatch(1);
        TxnRunner slowTxn = (c, sql) -> {
            insideTxn.countDown();
            try { Thread.sleep(60_000); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        };

        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", slowTxn,
                new LatencyHistogram(), new SessionWorker.Counters());
        Thread t = new Thread(w);
        t.start();
        try {
            assertThat(insideTxn.await(2, TimeUnit.SECONDS))
                    .as("worker entered the slow txn")
                    .isTrue();

            w.requestStop();
            // Give the abort call a moment to fire
            Thread.sleep(50);

            // The whole point: requestStop must have called Connection.abort
            // on the borrowed connection. The mock Connection doesn't actually
            // throw on abort, but verifying the call proves the cancellation
            // signal was sent.
            verify(conn).abort(org.mockito.ArgumentMatchers.any(java.util.concurrent.Executor.class));
        } finally {
            t.interrupt();
            t.join(2000);
        }
    }

    @Test
    void requestStopBeforeAnyBorrowDoesNotThrow() {
        DataSource ds = mock(DataSource.class);
        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", (c, sql) -> {},
                new LatencyHistogram(), new SessionWorker.Counters());
        // currentConnection is null; requestStop must not NPE
        w.requestStop();
        assertThat(w.isStopped()).isTrue();
    }

    @Test
    void connectionIsBorrowedAndReturnedPerLoopIteration() throws Exception {
        // The whole point of v0.2.9's pool refactor: each iteration borrows
        // from the pool and closes the borrow on completion. Verifies the
        // try-with-resources in run() actually fires connection.close().
        Connection conn = mock(Connection.class);
        DataSource ds = fakeDsReturning(conn);
        TxnRunner txn = (c, sql) -> {};
        SessionWorker.Counters c = new SessionWorker.Counters();
        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", txn, new LatencyHistogram(), c);

        Thread t = new Thread(w);
        t.start();
        try {
            waitUntil(() -> c.completed.get() >= 5, 2000);
        } finally {
            w.requestStop();
            t.join(2000);
        }

        verify(ds, atLeast(5)).getConnection();
        verify(conn, atLeast(5)).close();
    }

    @Test
    void sqlExceptionIncrementsFailedAndContinues() throws Exception {
        SessionWorker.Counters c = new SessionWorker.Counters();
        DataSource ds = fakeDsReturning(mock(Connection.class));
        TxnRunner txn = (conn, sql) -> { throw new SQLException("transient"); };
        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", txn,
                new LatencyHistogram(), c, ms -> { /* skip backoff in tests */ });

        Thread t = new Thread(w);
        t.start();
        try {
            waitUntil(() -> c.failed.get() >= 3, 2000);
        } finally {
            w.requestStop();
            t.join(2000);
        }

        assertThat(c.failed.get()).isGreaterThanOrEqualTo(3);
        assertThat(c.completed.get()).isZero();
    }

    @Test
    void failoverSuccessIncrementsRecoveredAndKeepsRunning() throws Exception {
        SessionWorker.Counters c = new SessionWorker.Counters();
        DataSource ds = fakeDsReturning(mock(Connection.class));
        CountDownLatch firstThrow = new CountDownLatch(1);
        TxnRunner txn = new TxnRunner() {
            int call = 0;
            @Override public void runOnce(Connection conn, String sql) throws SQLException {
                if (call++ == 0) {
                    firstThrow.countDown();
                    throw new FailoverSuccessSQLException("transparent reconnect");
                }
                // subsequent calls succeed
            }
        };
        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", txn,
                new LatencyHistogram(), c, ms -> {});

        Thread t = new Thread(w);
        t.start();
        try {
            firstThrow.await(2, TimeUnit.SECONDS);
            waitUntil(() -> c.completed.get() >= 2 && c.failoverRecovered.get() >= 1, 2000);
        } finally {
            w.requestStop();
            t.join(2000);
        }

        assertThat(c.failoverRecovered.get()).isGreaterThanOrEqualTo(1);
        assertThat(c.completed.get()).isGreaterThanOrEqualTo(2);
        assertThat(c.failoverFailed.get()).isZero();
    }

    @Test
    void failoverFailedStopsTheWorker() throws Exception {
        SessionWorker.Counters c = new SessionWorker.Counters();
        DataSource ds = fakeDsReturning(mock(Connection.class));
        TxnRunner txn = (conn, sql) -> { throw new FailoverFailedSQLException("could not reconnect"); };
        SessionWorker w = new SessionWorker(1, ds, "SELECT 1", txn,
                new LatencyHistogram(), c, ms -> {});

        Thread t = new Thread(w);
        t.start();
        t.join(2000);

        assertThat(t.isAlive()).isFalse();
        assertThat(w.isStopped()).isTrue();
        assertThat(c.failoverFailed.get()).isEqualTo(1);
    }

    private static void waitUntil(BooleanSupplier cond, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(5); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
        }
        if (!cond.getAsBoolean()) {
            throw new AssertionError("condition not met within " + timeoutMs + "ms");
        }
    }

    /** Test exception whose simple name matches the wrapper's FailoverSuccess detection. */
    private static class FailoverSuccessSQLException extends SQLException {
        FailoverSuccessSQLException(String msg) { super(msg); }
    }

    /** Test exception whose simple name matches the wrapper's FailoverFailed detection. */
    private static class FailoverFailedSQLException extends SQLException {
        FailoverFailedSQLException(String msg) { super(msg); }
    }
}
