package com.aurorawarmup.it;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.aws.RdsEvent;
import com.aurorawarmup.lazy.LazyAcuAdjustmentRunner;
import com.aurorawarmup.lazy.LazyAcuParams;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end IT for {@link LazyAcuAdjustmentRunner}.
 *
 * <p>Uses pure in-memory anonymous implementations of {@link RdsClient} and
 * {@link CloudWatchSampler} that simulate convergence by snapping the
 * "observed" ACU to the new {@code min} on each {@code modifyCluster} call.
 * Per-phase the WARMUP target equals the new band min ({@code warmed=128}),
 * the DROP target equals the new band min ({@code rangeMin=1.0}), the FLOOR
 * target equals {@code rangeMin=1.0}, so the convergence poller sees an
 * in-tolerance reading on the very first poll for each gated phase.
 *
 * <p>No Testcontainers / no LocalStack — the plan's mention of those was
 * aspirational; the real implementation here is fully in-memory.
 */
class LazyAcuAdjustmentIT {

    @Test
    void fullFivePhaseRunProducesSummaryJson() throws Exception {
        AtomicReference<AcuConfig> currentBand = new AtomicReference<>(new AcuConfig(2.0, 64.0));
        AtomicReference<Double> simulatedAcu = new AtomicReference<>(8.0);

        RdsClient rds = new RdsClient() {
            @Override public AcuConfig describeCluster(String id) { return currentBand.get(); }
            @Override public String describeClusterStatus(String id) { return "available"; }
            @Override public void modifyCluster(String id, double min, double max) {
                currentBand.set(new AcuConfig(min, max));
                // Snap to the new min for the simulation — we want phases to converge fast.
                simulatedAcu.set(min);
            }
            @Override public void modifyClusterFast(String id, double min, double max) {
                modifyCluster(id, min, max);
            }
            @Override public List<RdsEvent> describeRecentEvents(
                    String id, Duration window, List<String> categories) {
                return List.of();
            }
        };

        CloudWatchSampler cw = new CloudWatchSampler() {
            @Override public OptionalDouble latestAcu(String id) {
                return OptionalDouble.of(simulatedAcu.get());
            }
            @Override public OptionalDouble latestMetric(String id, String metricName, String statistic) {
                return OptionalDouble.of(simulatedAcu.get());
            }
            @Override public Optional<TimestampedSample> latestAcuWithTimestamp(String id) {
                return Optional.of(new TimestampedSample(Instant.now(), simulatedAcu.get()));
            }
        };

        Path out = Files.createTempDirectory("lazy-it");
        LazyAcuParams params = new LazyAcuParams(
                /* rangeMin */ 1.0,
                /* rangeMax */ 256.0,
                /* warmed   */ 128.0,
                /* dropMax  */ 8.0,
                /* settle   */ Duration.ofMillis(200),
                /* phaseTo  */ Duration.ofSeconds(5));
        int rc = new LazyAcuAdjustmentRunner("c-1", params, rds, cw, out).run();

        assertThat(rc).isEqualTo(0);

        Path summary = out.resolve("lazy-acu-summary.json");
        assertThat(Files.exists(summary)).isTrue();
        String json = Files.readString(summary);
        assertThat(json).contains("LAZY_FLOOR");
        assertThat(json).contains("LAZY_WARMUP");
        assertThat(json).contains("LAZY_DROP");
        assertThat(json).contains("LAZY_SETTLE");
        assertThat(json).contains("LAZY_RESTORE");
        assertThat(json).contains("\"converged\":true");

        // RESTORE writes the original band back at the end.
        assertThat(currentBand.get().min()).isEqualTo(2.0);
        assertThat(currentBand.get().max()).isEqualTo(64.0);

        // Trajectory CSV is written too.
        Path trajectory = out.resolve("lazy-acu-trajectory.csv");
        assertThat(Files.exists(trajectory)).isTrue();
        assertThat(Files.readString(trajectory)).startsWith(
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status");
    }
}
