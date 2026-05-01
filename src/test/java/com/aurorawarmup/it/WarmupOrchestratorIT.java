package com.aurorawarmup.it;

import com.aurorawarmup.aws.CloudWatchSampler.TimestampedSample;
import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.prep.AcuPreparer;
import com.aurorawarmup.session.ConnectionFactory;
import com.aurorawarmup.session.JdbcPool;
import com.aurorawarmup.session.SessionPool;
import com.aurorawarmup.session.SessionWorker;
import com.aurorawarmup.session.WrapperPluginConfig;
import com.aurorawarmup.sql.ReadOnlyTxnWrapper;
import com.aurorawarmup.warmup.Phase;
import com.aurorawarmup.warmup.StepRow;
import com.aurorawarmup.warmup.WarmupOrchestrator;
import com.aurorawarmup.warmup.WarmupParams;
import com.aurorawarmup.warmup.WarmupResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * End-to-end IT for {@link WarmupOrchestrator}: real Testcontainers PG drives
 * the {@link SessionPool}; the AcuPreparer is mocked (no real RDS) and the CW
 * reader is a synthetic supplier whose ACU value is a function of currently-active
 * sessions, simulating an Aurora cluster's response curve.
 *
 * <p>Step durations and CW poll intervals are dialed down to milliseconds so the
 * test completes in seconds rather than minutes.</p>
 */
class WarmupOrchestratorIT {

    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("warmup")
            .withUsername("warmup_orch")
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
    void rampUpAndSearchDownAgainstRealPgDrivesPoolThroughExpectedSizes() throws Exception {
        SessionWorker.Counters counters = new SessionWorker.Counters();
        try (JdbcPool jdbc = JdbcPool.builder()
                .jdbcUrl(PG.getJdbcUrl())
                .user(PG.getUsername())
                .password(PG.getPassword())
                .plugins(WrapperPluginConfig.empty())
                .initialSize(1)
                .skipJdbcUrlRewrite(true)
                .build();
             SessionPool pool = new SessionPool(
                jdbc.dataSource(), jdbc::resize,
                "SELECT pg_sleep(0.01)", new ReadOnlyTxnWrapper(false),
                new LatencyHistogram(), counters, Duration.ofSeconds(3))) {

            // ACU model: 1 ACU + 1 per active session, capped at 8.
            final double acuMax = 8.0;
            AtomicLong cwCallCount = new AtomicLong();
            java.util.function.Supplier<Optional<TimestampedSample>> cwReader = () -> {
                int active = pool.activeCount();
                double acu = Math.min(1.0 + active, acuMax);
                Instant ts = Instant.ofEpochSecond(60L * cwCallCount.incrementAndGet());
                return Optional.of(new TimestampedSample(ts, acu));
            };

            // Tight params so the test runs in ~5s
            WarmupParams params = new WarmupParams(
                    /*initialSessions*/   1,
                    /*multiplier*/        2,
                    /*maxSessions*/       16,
                    /*stepDuration*/      Duration.ofMillis(150),
                    /*prepTimeout*/       Duration.ofSeconds(1),
                    /*cooldownTimeout*/   Duration.ofSeconds(1),
                    /*dropBuffer*/        Duration.ofMillis(50),
                    /*intraStepCwPoll*/   Duration.ofMillis(30),
                    /*maxConvTol*/        0.25,
                    /*maxConvSamples*/    2,
                    /*dropTol*/           0.5,
                    /*dropSamples*/       2);

            List<StepRow> steps = new ArrayList<>();
            List<Phase> phases = new ArrayList<>();
            AcuPreparer prep = mock(AcuPreparer.class);

            WarmupOrchestrator orch = new WarmupOrchestrator(
                    "test-cluster", 1.0, acuMax, params,
                    pool::setTargetSize,
                    pool::activeCount,
                    cwReader,
                    prep,
                    Clock.systemUTC(),
                    WarmupOrchestrator.Sleeper.REAL,
                    steps::add,
                    phases::add);

            WarmupResult r = orch.run();

            assertThat(phases).contains(
                    Phase.PREP_PRE_COOLDOWN, Phase.WARMUP_RAMP, Phase.SEARCH_DOWN,
                    Phase.DROP_BUFFER, Phase.COOLDOWN, Phase.DONE);
            assertThat(r.warmupConverged()).isTrue();
            assertThat(r.warmupCapped()).isFalse();
            // Ramp 1→2→4→8 (acu = 9 capped at 8 ⇒ converges at sessions=8) or sometimes earlier
            // depending on poll timing. Just assert peak is in the [4,8] range.
            assertThat(r.warmupPeakSessions()).isBetween(4, 8);
            assertThat(r.searchDownExecuted()).isTrue();
            assertThat(r.minSustainSessions()).isNotNull();
            assertThat(steps).isNotEmpty();
            assertThat(counters.completed.get()).as("real PG queries did execute").isGreaterThan(0);
        }
    }
}
