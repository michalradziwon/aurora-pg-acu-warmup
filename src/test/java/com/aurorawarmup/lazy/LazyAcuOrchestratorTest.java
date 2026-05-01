package com.aurorawarmup.lazy;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.metrics.DbReading;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.OptionalDouble;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class LazyAcuOrchestratorTest {

    private LazyAcuParams params() {
        return new LazyAcuParams(1.0, 256.0, 128.0, 8.0,
                Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    private static Supplier<OptionalDouble> alwaysAt(double v) {
        return () -> OptionalDouble.of(v);
    }

    @Test
    void snapshotsOriginalBandAndRestoresAtEnd() {
        RdsClient rds = mock(RdsClient.class);
        AcuConfig original = new AcuConfig(2.0, 64.0);
        when(rds.describeCluster("c-1")).thenReturn(original);

        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                "c-1", params(), rds, alwaysAt(1.0),
                Clock.systemUTC(), Duration.ofMillis(0));

        orch.run();

        verify(rds).describeCluster("c-1");
        // RESTORE always runs in finally — last modify call returns the band to original.
        verify(rds, atLeastOnce()).modifyCluster("c-1", 2.0, 64.0);
    }

    @Test
    void lazyFloorPinsBandToRangeMinAndPollsUntilConverged() {
        RdsClient rds = mock(RdsClient.class);
        AcuConfig original = new AcuConfig(2.0, 64.0);
        when(rds.describeCluster("c-1")).thenReturn(original);

        // ACU reader returns values converging to range_min=1.0
        java.util.Deque<OptionalDouble> readings = new java.util.ArrayDeque<>(java.util.List.of(
                OptionalDouble.of(1.4),
                OptionalDouble.of(0.8)));
        Supplier<OptionalDouble> acuReader = () ->
                readings.isEmpty() ? OptionalDouble.of(1.0) : readings.pollFirst();

        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                "c-1", params(), rds, acuReader, Clock.systemUTC(), Duration.ofMillis(0));
        LazyAcuResult result = orch.run();

        // FLOOR set the band to [1, 1]
        verify(rds).modifyCluster("c-1", 1.0, 1.0);
        assertThat(result.phases()).anySatisfy(row -> {
            assertThat(row.phase()).isEqualTo(LazyPhase.LAZY_FLOOR);
            assertThat(row.bandMin()).isEqualTo(1.0);
            assertThat(row.bandMax()).isEqualTo(1.0);
            assertThat(row.converged()).isTrue();
        });
    }

    @Test
    void lazyWarmupSetsBandToWarmedAndRangeMaxAndConverges() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster("c-1")).thenReturn(new AcuConfig(2.0, 64.0));

        // FLOOR converges at 1, then WARMUP converges at 128.
        java.util.Deque<OptionalDouble> readings = new java.util.ArrayDeque<>(java.util.List.of(
                // FLOOR
                OptionalDouble.of(1.2), OptionalDouble.of(0.9),
                // WARMUP
                OptionalDouble.of(127.6), OptionalDouble.of(128.2)));
        Supplier<OptionalDouble> acuReader = () ->
                readings.isEmpty() ? OptionalDouble.of(128.0) : readings.pollFirst();

        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                "c-1", params(), rds, acuReader, Clock.systemUTC(), Duration.ofMillis(0));
        LazyAcuResult result = orch.run();

        verify(rds).modifyCluster("c-1", 128.0, 256.0);
        assertThat(result.phases()).anySatisfy(row -> {
            assertThat(row.phase()).isEqualTo(LazyPhase.LAZY_WARMUP);
            assertThat(row.bandMin()).isEqualTo(128.0);
            assertThat(row.bandMax()).isEqualTo(256.0);
            assertThat(row.converged()).isTrue();
        });
    }

    @Test
    void lazyDropSetsBandToRangeMinAndDropMaxAndConvergesAtRangeMin() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster("c-1")).thenReturn(new AcuConfig(2.0, 64.0));

        java.util.Deque<OptionalDouble> readings = new java.util.ArrayDeque<>(java.util.List.of(
                // FLOOR
                OptionalDouble.of(1.2), OptionalDouble.of(0.9),
                // WARMUP
                OptionalDouble.of(127.6), OptionalDouble.of(128.2),
                // DROP
                OptionalDouble.of(1.3), OptionalDouble.of(0.8)));
        Supplier<OptionalDouble> acuReader = () ->
                readings.isEmpty() ? OptionalDouble.of(1.0) : readings.pollFirst();

        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                "c-1", params(), rds, acuReader, Clock.systemUTC(), Duration.ofMillis(0));
        LazyAcuResult result = orch.run();

        verify(rds).modifyCluster("c-1", 1.0, 8.0);
        assertThat(result.phases()).anySatisfy(row -> {
            assertThat(row.phase()).isEqualTo(LazyPhase.LAZY_DROP);
            assertThat(row.bandMin()).isEqualTo(1.0);
            assertThat(row.bandMax()).isEqualTo(8.0);
            assertThat(row.converged()).isTrue();
        });
    }

    @Test
    void lazySettleSetsBandToFullRangeAndObservesForSettleDuration() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster("c-1")).thenReturn(new AcuConfig(2.0, 64.0));

        java.util.Deque<OptionalDouble> readings = new java.util.ArrayDeque<>(java.util.List.of(
                // FLOOR
                OptionalDouble.of(1.2), OptionalDouble.of(0.9),
                // WARMUP
                OptionalDouble.of(127.6), OptionalDouble.of(128.2),
                // DROP
                OptionalDouble.of(1.3), OptionalDouble.of(0.8)));
        Supplier<OptionalDouble> acuReader = () ->
                readings.isEmpty() ? OptionalDouble.of(1.5) : readings.pollFirst();

        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                "c-1", params(), rds, acuReader, Clock.systemUTC(), Duration.ofMillis(0));
        LazyAcuResult result = orch.run();

        verify(rds).modifyCluster("c-1", 1.0, 256.0);
        assertThat(result.phases()).anySatisfy(row -> {
            assertThat(row.phase()).isEqualTo(LazyPhase.LAZY_SETTLE);
            assertThat(row.bandMin()).isEqualTo(1.0);
            assertThat(row.bandMax()).isEqualTo(256.0);
            // Convergence is not the gate — record finalAcu but converged is informational
            assertThat(row.finalAcu()).isNotNull();
        });
    }

    @Test
    void phaseTimeoutMarksPhaseNotConvergedAndContinues() {
        // phaseTimeout in params() is 2s. The reader never returns a value close to
        // any target, so every phase will time out — but the run still proceeds and
        // RESTORE still happens.
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster("c-1")).thenReturn(new AcuConfig(2.0, 64.0));
        Supplier<OptionalDouble> acuReader = () -> OptionalDouble.of(50.0);   // never matches anything

        LazyAcuParams shortParams = new LazyAcuParams(1.0, 256.0, 128.0, 8.0,
                Duration.ofMillis(50), Duration.ofMillis(100));
        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                "c-1", shortParams, rds, acuReader, Clock.systemUTC(), Duration.ofMillis(0));
        LazyAcuResult result = orch.run();

        // FLOOR, WARMUP, DROP all timed out -> not converged
        long notConverged = result.phases().stream()
                .filter(p -> p.phase() == LazyPhase.LAZY_FLOOR
                          || p.phase() == LazyPhase.LAZY_WARMUP
                          || p.phase() == LazyPhase.LAZY_DROP)
                .filter(p -> !p.converged())
                .count();
        assertThat(notConverged).isEqualTo(3);
        // RESTORE still ran
        verify(rds).modifyCluster("c-1", 2.0, 64.0);
    }

    @Test
    void rdsModifyExceptionDuringPhaseStillTriggersRestore() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster("c-1")).thenReturn(new AcuConfig(2.0, 64.0));
        // FLOOR's modifyCluster throws; subsequent calls succeed.
        doThrow(new RuntimeException("simulated control-plane error"))
                .when(rds).modifyCluster("c-1", 1.0, 1.0);

        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                "c-1", params(), rds, alwaysAt(1.0), Clock.systemUTC(), Duration.ofMillis(0));

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(orch::run);
        verify(rds).modifyCluster("c-1", 2.0, 64.0);
    }

    @Test
    void formatDbContextRendersAllFields() {
        DbReading r = new DbReading(2.0, 5, 12.4, 1024.0, 1.5, 0.42);
        String out = LazyAcuOrchestrator.formatDbContext(r);
        assertThat(out).isEqualTo(
                "min_acu=? max_acu=? cluster_status=? failover=0 db_conn=5 db_cpu_pct=12 db_freeable_memory_mb=1024 db_load=0.42");
    }

    @Test
    void formatDbContextRendersQuestionMarksWhenAllNull() {
        String out = LazyAcuOrchestrator.formatDbContext(DbReading.empty());
        assertThat(out).isEqualTo(
                "min_acu=? max_acu=? cluster_status=? failover=0 db_conn=? db_cpu_pct=? db_freeable_memory_mb=? db_load=?");
    }

    @Test
    void formatPollContextLeadsWithBandMinMax() {
        DbReading r = new DbReading(2.0, 5, 12.4, 1024.0, 1.5, 0.42);
        String out = LazyAcuOrchestrator.formatPollContext(1.0, 8.0, r, "available");
        assertThat(out).isEqualTo(
                "min_acu=1.00 max_acu=8.00 cluster_status=available failover=0 db_conn=5 db_cpu_pct=12 db_freeable_memory_mb=1024 db_load=0.42");
    }

    @Test
    void formatPollContextRendersModifyingStatus() {
        DbReading r = new DbReading(2.0, 5, 12.4, 1024.0, 1.5, 0.42);
        String out = LazyAcuOrchestrator.formatPollContext(1.0, 8.0, r, "modifying");
        assertThat(out).contains("cluster_status=modifying");
    }
}
