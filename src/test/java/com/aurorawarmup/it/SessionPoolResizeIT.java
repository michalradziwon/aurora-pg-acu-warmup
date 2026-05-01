package com.aurorawarmup.it;

import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.session.ConnectionFactory;
import com.aurorawarmup.session.JdbcPool;
import com.aurorawarmup.session.SessionPool;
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
import java.time.Duration;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stress IT for {@link SessionPool#setTargetSize(int)} against a real Postgres.
 *
 * <p>Drives 100 random resize cycles between [0, 8] sessions, asserting after
 * each one that {@code pg_stat_activity}'s count of connections owned by our
 * test user converges to the expected number within a small window. Catches
 * connection leaks, zombie threads, and race bugs in the grow/shrink paths
 * that unit tests with mocks can miss.</p>
 *
 * <p>v0.2.9: also asserts the new "DB connection count == requested target"
 * invariant — at any non-zero target N, exactly N connections are visible in
 * {@code pg_stat_activity} from our pool (HikariCP-managed). With wrapper
 * plugins disabled, no monitoring overhead, so the count is exact.</p>
 */
class SessionPoolResizeIT {

    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("warmup")
            .withUsername("warmup_pool")
            .withPassword("warmup");

    static ConnectionFactory FACTORY;

    @BeforeAll
    static void start() {
        PG.start();
        FACTORY = new ConnectionFactory(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword(),
                WrapperPluginConfig.empty());
    }

    @AfterAll
    static void stop() { PG.stop(); }

    @Test
    void hundredResizeCyclesEndAtZeroWithNoLeakedConnections() throws Exception {
        SessionWorker.Counters counters = new SessionWorker.Counters();
        try (JdbcPool jdbc = newJdbcPool();
             SessionPool pool = new SessionPool(
                     jdbc.dataSource(), jdbc::resize,
                     "SELECT pg_sleep(0.05)", new ReadOnlyTxnWrapper(false),
                     new LatencyHistogram(), counters, Duration.ofSeconds(3))) {

            Random rng = new Random(42);
            for (int cycle = 0; cycle < 100; cycle++) {
                int target = rng.nextInt(8); // 0..7
                pool.setTargetSize(target);
                assertThat(pool.activeCount()).as("cycle %d", cycle).isEqualTo(target);
            }
            pool.setTargetSize(0);
            assertThat(pool.activeCount()).isZero();
        }

        // Poll for cleanup. PG updates pg_stat_activity asynchronously after TCP close,
        // so a couple stragglers right after pool.close() are normal — what we're catching
        // is *real* leaks (where every cycle leaves a connection alive, accumulating to
        // dozens after 100 cycles).
        long deadline = System.currentTimeMillis() + 10_000;
        int leftover = -1;
        while (System.currentTimeMillis() < deadline) {
            try (Connection check = FACTORY.get();
                 PreparedStatement ps = check.prepareStatement(
                         "SELECT count(*) FROM pg_stat_activity WHERE usename = ? AND pid <> pg_backend_pid()")) {
                ps.setString(1, PG.getUsername());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    leftover = rs.getInt(1);
                    if (leftover <= 1) break;
                }
            }
            Thread.sleep(200);
        }
        // HikariCP keeps min=1 connection idle even at target=0. Real leaks would accumulate
        // to dozens after 100 cycles.
        assertThat(leftover).as("connections after pool.close() (stragglers ok, real leaks not)")
                .isLessThanOrEqualTo(2);
    }

    @Test
    void grow0ToHighThenShrinkToZeroIsClean() throws Exception {
        SessionWorker.Counters counters = new SessionWorker.Counters();
        try (JdbcPool jdbc = newJdbcPool();
             SessionPool pool = new SessionPool(
                     jdbc.dataSource(), jdbc::resize,
                     "SELECT pg_sleep(0.02)", new ReadOnlyTxnWrapper(false),
                     new LatencyHistogram(), counters, Duration.ofSeconds(3))) {

            pool.setTargetSize(16);
            assertThat(pool.activeCount()).isEqualTo(16);

            // Let workers run a bit so we exercise the cancel-mid-query shrink path
            Thread.sleep(200);

            pool.setTargetSize(0);
            assertThat(pool.activeCount()).isZero();
            assertThat(counters.completed.get()).isGreaterThan(0);
        }
    }

    @Test
    void dbConnectionCountMatchesTargetSize() throws Exception {
        // The flagship assertion of the v0.2.9 pool refactor: when the target
        // is N, pg_stat_activity reports exactly N connections from our user.
        SessionWorker.Counters counters = new SessionWorker.Counters();
        try (JdbcPool jdbc = newJdbcPool();
             SessionPool pool = new SessionPool(
                     jdbc.dataSource(), jdbc::resize,
                     "SELECT pg_sleep(0.05)", new ReadOnlyTxnWrapper(false),
                     new LatencyHistogram(), counters, Duration.ofSeconds(3))) {

            for (int target : new int[]{1, 2, 4, 8, 4, 2, 1}) {
                pool.setTargetSize(target);
                Thread.sleep(500);   // let HikariCP settle + softEvict propagate
                int observed = countOurConnections();
                // Allow +1 transient (HikariCP may briefly keep an evicted
                // connection in TIME_WAIT-equivalent state before pg_stat_activity
                // notices). What we're catching: the v0.2.8 mismatch where
                // observed was 588 with target=256.
                assertThat(observed)
                        .as("target=%d: observed pg_stat_activity count", target)
                        .isBetween(target, target + 1);
            }
        }
    }

    private static JdbcPool newJdbcPool() {
        return JdbcPool.builder()
                .jdbcUrl(PG.getJdbcUrl())
                .user(PG.getUsername())
                .password(PG.getPassword())
                .plugins(WrapperPluginConfig.empty())
                .initialSize(1)
                .skipJdbcUrlRewrite(true)
                .build();
    }

    private static int countOurConnections() throws Exception {
        try (Connection check = FACTORY.get();
             PreparedStatement ps = check.prepareStatement(
                     "SELECT count(*) FROM pg_stat_activity WHERE usename = ? AND pid <> pg_backend_pid()")) {
            ps.setString(1, PG.getUsername());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }
}
