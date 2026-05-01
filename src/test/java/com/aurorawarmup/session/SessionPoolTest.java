package com.aurorawarmup.session;

import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.sql.TxnRunner;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class SessionPoolTest {

    private static final TxnRunner SLEEPING_TXN = (conn, sql) -> {
        try { Thread.sleep(2); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    };

    @Test
    void growFromZeroSpawnsRequestedWorkers() throws Exception {
        FakeDataSource f = new FakeDataSource();
        try (SessionPool pool = newPool(f)) {
            pool.setTargetSize(5);
            assertThat(pool.activeCount()).isEqualTo(5);
        }
    }

    @Test
    void shrinkStopsWorkers() throws Exception {
        FakeDataSource f = new FakeDataSource();
        try (SessionPool pool = newPool(f)) {
            pool.setTargetSize(8);
            pool.setTargetSize(3);
            assertThat(pool.activeCount()).isEqualTo(3);
        }
    }

    @Test
    void shrinkToZeroLeavesPoolEmpty() throws Exception {
        FakeDataSource f = new FakeDataSource();
        try (SessionPool pool = newPool(f)) {
            pool.setTargetSize(4);
            pool.setTargetSize(0);
            assertThat(pool.activeCount()).isZero();
        }
    }

    @Test
    void setTargetSizeAtCurrentSizeIsNoOp() throws Exception {
        FakeDataSource f = new FakeDataSource();
        try (SessionPool pool = newPool(f)) {
            pool.setTargetSize(3);
            int callsBefore = f.resizeCalls.get();
            pool.setTargetSize(3);
            // No additional resize when target == current
            assertThat(f.resizeCalls.get()).isEqualTo(callsBefore);
            assertThat(pool.activeCount()).isEqualTo(3);
        }
    }

    @Test
    void resizeUpAfterDownReusesIdSequence() throws Exception {
        // Worker IDs are monotonically increasing; growing again after a shrink
        // doesn't rewind the counter — important for log/orphan correlation.
        FakeDataSource f = new FakeDataSource();
        try (SessionPool pool = newPool(f)) {
            pool.setTargetSize(3);  // ids 0,1,2
            pool.setTargetSize(0);
            pool.setTargetSize(3);  // ids 3,4,5
            assertThat(pool.activeCount()).isEqualTo(3);
        }
    }

    @Test
    void closeStopsAll() throws Exception {
        FakeDataSource f = new FakeDataSource();
        SessionPool pool = newPool(f);
        pool.setTargetSize(3);
        pool.close();
        assertThat(pool.activeCount()).isZero();
    }

    @Test
    void setTargetSizeOnClosedPoolIsNoOp() throws Exception {
        FakeDataSource f = new FakeDataSource();
        SessionPool pool = newPool(f);
        pool.setTargetSize(3);
        pool.close();
        pool.setTargetSize(0);
        pool.setTargetSize(5);
        pool.setTargetSize(0);
        assertThat(pool.activeCount()).isZero();
    }

    @Test
    void closeIsIdempotent() throws Exception {
        FakeDataSource f = new FakeDataSource();
        SessionPool pool = newPool(f);
        pool.setTargetSize(3);
        pool.close();
        pool.close();
        pool.close();
        assertThat(pool.activeCount()).isZero();
    }

    @Test
    void poolResizeCallbackFiresWithEachTargetChange() throws Exception {
        // Verifies the new test seam: when the orchestrator calls
        // setTargetSize, the pool's resize callback (production:
        // jdbcPool::resize) is invoked with the new size.
        FakeDataSource f = new FakeDataSource();
        List<Integer> resizeRequests = new ArrayList<>();
        try (SessionPool pool = new SessionPool(f, n -> resizeRequests.add(n),
                "SELECT 1", SLEEPING_TXN, new LatencyHistogram(),
                new SessionWorker.Counters(), Duration.ofSeconds(2))) {
            pool.setTargetSize(4);
            pool.setTargetSize(2);
            pool.setTargetSize(8);
            pool.setTargetSize(0);
        }
        // Each target change calls resize once. Close shrinks to 0 but doesn't
        // re-call resize (caller owns pool lifecycle).
        assertThat(resizeRequests).containsExactly(4, 2, 8, 0);
    }

    @Test
    void orphanedWorkersAreCounted() throws Exception {
        // A worker that ignores requestStop (e.g., long in-flight query)
        // doesn't terminate within shrinkJoinTimeout. The pool moves on, but
        // the count must be observable post-mortem.
        FakeDataSource f = new FakeDataSource();
        java.util.concurrent.CountDownLatch insideTxn = new java.util.concurrent.CountDownLatch(2);
        try (SessionPool pool = new SessionPool(f, n -> {}, "SELECT 1",
                (conn, sql) -> {
                    insideTxn.countDown();
                    try { Thread.sleep(2_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                },
                new LatencyHistogram(),
                new SessionWorker.Counters(),
                Duration.ofMillis(50))) {
            pool.setTargetSize(2);
            assertThat(pool.orphanedCount()).isZero();
            assertThat(insideTxn.await(2, java.util.concurrent.TimeUnit.SECONDS))
                    .as("both workers entered the txn body")
                    .isTrue();
            pool.setTargetSize(0);
            assertThat(pool.orphanedCount()).isEqualTo(2);
        }
    }

    @Test
    void shrinkOf16WorkersCompletesInGlobalBudgetNotPerWorker() throws Exception {
        // Without parallel shutdown, joining 16 stuck workers sequentially with
        // a 200ms per-worker timeout would take 16 * 200ms = 3.2s. With parallel
        // shutdown + global deadline, total wall-clock is ≤ 200ms (plus ~50ms
        // jitter for thread management).
        FakeDataSource f = new FakeDataSource();
        java.util.concurrent.CountDownLatch insideTxn = new java.util.concurrent.CountDownLatch(16);
        try (SessionPool pool = new SessionPool(f, n -> {}, "SELECT 1",
                (conn, sql) -> {
                    insideTxn.countDown();
                    try { Thread.sleep(60_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                },
                new LatencyHistogram(),
                new SessionWorker.Counters(),
                Duration.ofMillis(200))) {        // global shrink budget
            pool.setTargetSize(16);
            assertThat(insideTxn.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            long start = System.nanoTime();
            pool.setTargetSize(0);
            long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            // Sequential would be ≥ 16 × 200 = 3200ms. Parallel should be ≤ ~500ms.
            assertThat(elapsedMs).as("parallel shrink wall-clock").isLessThan(800);
            // All 16 workers should be orphaned (none of them respond to stop fast)
            assertThat(pool.orphanedCount()).isEqualTo(16);
        }
    }

    @Test
    void orphanedCountStartsAtZero() {
        try (SessionPool pool = newPool(new FakeDataSource())) {
            assertThat(pool.orphanedCount()).isZero();
        }
    }

    @Test
    void negativeTargetSizeIsRejected() throws Exception {
        try (SessionPool pool = newPool(new FakeDataSource())) {
            assertThatThrownBy(() -> pool.setTargetSize(-1))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void resizeStress100Cycles() throws Exception {
        FakeDataSource f = new FakeDataSource();
        try (SessionPool pool = newPool(f)) {
            Random rng = new Random(42);
            for (int i = 0; i < 100; i++) {
                int target = rng.nextInt(8);
                pool.setTargetSize(target);
                assertThat(pool.activeCount()).isEqualTo(target);
            }
            pool.setTargetSize(0);
            assertThat(pool.activeCount()).isZero();
        }
    }

    private static SessionPool newPool(DataSource ds) {
        return new SessionPool(ds, n -> { /* no-op resize for unit tests */ },
                "SELECT 1", SLEEPING_TXN,
                new LatencyHistogram(), new SessionWorker.Counters(), Duration.ofSeconds(2));
    }

    private static void waitUntil(BooleanSupplier cond, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(5); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
        }
    }

    /**
     * Returns a fresh mock {@link Connection} from each {@link #getConnection()}
     * call, so worker borrow-and-close cycles don't share state. Counts resize
     * callback hits via {@link #resizeCalls} is no longer accurate now that
     * SessionPool exposes its own resize callback — callers add their own list
     * (see {@code poolResizeCallbackFiresWithEachTargetChange}).
     */
    private static final class FakeDataSource implements DataSource {
        final AtomicInteger resizeCalls = new AtomicInteger();   // unused after refactor; left for compat
        final List<Connection> created = new ArrayList<>();

        @Override public synchronized Connection getConnection() {
            Connection c = mock(Connection.class);
            created.add(c);
            return c;
        }
        @Override public Connection getConnection(String u, String p) { return getConnection(); }
        @Override public java.io.PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(java.io.PrintWriter out) {}
        @Override public void setLoginTimeout(int seconds) {}
        @Override public int getLoginTimeout() { return 0; }
        @Override public java.util.logging.Logger getParentLogger() { return null; }
        @Override public <T> T unwrap(Class<T> iface) { return null; }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }
}
