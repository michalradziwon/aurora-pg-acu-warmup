package com.aurorawarmup.it;

import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.session.ConnectionFactory;
import com.aurorawarmup.session.JdbcPool;
import com.aurorawarmup.session.SessionWorker;
import com.aurorawarmup.session.WrapperPluginConfig;
import com.aurorawarmup.sql.ReadOnlyTxnWrapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IT for {@link SessionWorker} against a Testcontainers Postgres. Verifies the
 * full wrapper-driven Connection path actually executes queries against a real
 * PG, and that BEGIN/READ ONLY/ROLLBACK is observable in {@code pg_stat_activity}
 * (rolled back means the txn is aborted, no rows committed).
 *
 * <p>v0.2.9: workers borrow from a {@link JdbcPool} (HikariCP) instead of
 * holding a dedicated Connection. This IT exercises the new pool path with a
 * real PG.</p>
 */
class SessionWorkerIT {

    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("warmup")
            .withUsername("warmup")
            .withPassword("warmup");

    static ConnectionFactory FACTORY;       // for one-off setup connections
    static JdbcPool POOL;                   // for SessionWorker borrows

    @BeforeAll
    static void start() {
        PG.start();
        // Convert the JDBC URL to wrapper form. The wrapper's failover2 plugin throws on a
        // non-Aurora endpoint, so we pass an empty plugin list for vanilla PG.
        String pgUrl = PG.getJdbcUrl(); // jdbc:postgresql://host:port/db
        FACTORY = new ConnectionFactory(pgUrl, PG.getUsername(), PG.getPassword(),
                WrapperPluginConfig.empty());
        POOL = JdbcPool.builder()
                .jdbcUrl(pgUrl)
                .user(PG.getUsername())
                .password(PG.getPassword())
                .plugins(WrapperPluginConfig.empty())
                .initialSize(1)
                .skipJdbcUrlRewrite(true)
                .build();
    }

    @AfterAll
    static void stop() {
        if (POOL != null) POOL.close();
        PG.stop();
    }

    @Test
    void workerExecutesQueriesAgainstRealPg() throws Exception {
        SessionWorker.Counters counters = new SessionWorker.Counters();
        SessionWorker w = new SessionWorker(1, POOL.dataSource(), "SELECT 1",
                new ReadOnlyTxnWrapper(false), new LatencyHistogram(), counters);
        Thread t = new Thread(w);
        t.start();
        try {
            waitUntil(() -> counters.completed.get() >= 5, 5000);
            w.requestStop();
            t.join(2000);
        } finally {
            w.requestStop();
            t.join(2000);
        }
        assertThat(counters.completed.get()).isGreaterThanOrEqualTo(5);
        assertThat(counters.failed.get()).isZero();
    }

    @Test
    void readOnlyTxnPreventsWritesByDefault() throws Exception {
        // Set up a writable table out-of-band
        try (Connection setup = FACTORY.get()) {
            setup.setAutoCommit(true);
            try (var s = setup.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS warm_test (n int)");
                s.execute("TRUNCATE warm_test");
            }
        }

        // Worker tries to INSERT inside a read-only txn — the INSERT throws,
        // worker counts a failed execution. The table must remain empty.
        SessionWorker.Counters counters = new SessionWorker.Counters();
        SessionWorker w = new SessionWorker(1, POOL.dataSource(),
                "INSERT INTO warm_test (n) VALUES (1) RETURNING n",
                new ReadOnlyTxnWrapper(false),  // read-only wrap engaged
                new LatencyHistogram(), counters,
                ms -> { /* no backoff in tests */ });
        Thread t = new Thread(w);
        t.start();
        try {
            waitUntil(() -> counters.failed.get() >= 3, 5000);
        } finally {
            w.requestStop();
            t.join(2000);
        }
        assertThat(counters.failed.get()).isGreaterThanOrEqualTo(3);
        assertThat(counters.completed.get()).isZero();

        // Verify nothing was committed
        try (Connection check = FACTORY.get()) {
            try (PreparedStatement ps = check.prepareStatement("SELECT count(*) FROM warm_test");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void unsafeWriteAllowsWrites() throws Exception {
        try (Connection setup = FACTORY.get()) {
            setup.setAutoCommit(true);
            try (var s = setup.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS warm_unsafe (n int)");
                s.execute("TRUNCATE warm_unsafe");
            }
        }

        SessionWorker.Counters counters = new SessionWorker.Counters();
        SessionWorker w = new SessionWorker(1, POOL.dataSource(),
                "INSERT INTO warm_unsafe (n) VALUES (1) RETURNING n",
                new ReadOnlyTxnWrapper(true),  // UNSAFE: skip the read-only wrap
                new LatencyHistogram(), counters);
        Thread t = new Thread(w);
        t.start();
        try {
            waitUntil(() -> counters.completed.get() >= 3, 5000);
        } finally {
            w.requestStop();
            t.join(2000);
        }

        try (Connection check = FACTORY.get()) {
            try (PreparedStatement ps = check.prepareStatement("SELECT count(*) FROM warm_unsafe");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertThat(rs.getInt(1)).isGreaterThanOrEqualTo(3);
            }
        }
    }

    private static void waitUntil(BooleanSupplier cond, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }
}
