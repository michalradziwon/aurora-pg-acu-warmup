package com.aurorawarmup.it;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.aws.RdsEvent;
import com.aurorawarmup.config.SweepConfig;
import com.aurorawarmup.lazy.LazySweepRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end ITs for {@link LazySweepRunner} — drives the full
 * cartesian-sweep + comparison-report pipeline against in-memory mocks.
 *
 * <p>Three scenarios:
 * <ol>
 *   <li>{@link #singleDimensionCartesianProducesAllRunArtifactsAndCompareReport}
 *       — three points over {@code acu-drop-max}, all converge.</li>
 *   <li>{@link #twoDimensionCartesianProducesFourLabeledRuns} — 2×2 cartesian
 *       over {@code acu-warmed} × {@code acu-drop-max}.</li>
 *   <li>{@link #partialFailureSweepStillProducesCompareForRemainingRuns} —
 *       one run hits a phase-timeout; sweep continues; compare HTML omits the
 *       failed run.</li>
 * </ol>
 *
 * <p>The mocks snap "observed ACU" to whatever {@code modifyCluster}'s new
 * {@code min} is, so every gated phase converges on the very first poll.
 * For the failure scenario, a counter inside the mock identifies the bad
 * run by its position in the sequence and pins ACU at a divergent value
 * for that run only.</p>
 */
class LazySweepIT {

    /** Builds a CW sampler that always returns the current {@code simulatedAcu}. */
    private static CloudWatchSampler cwFor(AtomicReference<Double> simulatedAcu) {
        return new CloudWatchSampler() {
            @Override public OptionalDouble latestAcu(String id) {
                return OptionalDouble.of(simulatedAcu.get());
            }
            @Override public OptionalDouble latestMetric(String id, String metric, String stat) {
                return OptionalDouble.of(simulatedAcu.get());
            }
            @Override public Optional<TimestampedSample> latestAcuWithTimestamp(String id) {
                return Optional.of(new TimestampedSample(Instant.now(), simulatedAcu.get()));
            }
        };
    }

    /** Snap-converging RDS mock: every modify sets the cluster band and snaps ACU to the new min. */
    private static RdsClient snapConvergingRds(AtomicReference<AcuConfig> band,
                                               AtomicReference<Double> simulatedAcu) {
        band.set(new AcuConfig(2.0, 64.0));
        simulatedAcu.set(8.0);
        return new RdsClient() {
            @Override public AcuConfig describeCluster(String id) { return band.get(); }
            @Override public String describeClusterStatus(String id) { return "available"; }
            @Override public void modifyCluster(String id, double min, double max) {
                band.set(new AcuConfig(min, max));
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
    }

    @Test
    void singleDimensionCartesianProducesAllRunArtifactsAndCompareReport(@TempDir Path tmp)
            throws Exception {
        Path yaml = tmp.resolve("sweep.yaml");
        Files.writeString(yaml, """
                base:
                  acu-range-min: 1
                  acu-range-max: 256
                  acu-warmed: 128
                  settle-duration: 1s
                  phase-timeout: 5s
                matrix:
                  acu-drop-max: [4, 8, 16]
                cooldown-between-runs: 0s
                """);
        SweepConfig cfg = SweepConfig.load(yaml);

        AtomicReference<AcuConfig> band = new AtomicReference<>();
        AtomicReference<Double> acu = new AtomicReference<>();
        RdsClient rds = snapConvergingRds(band, acu);
        CloudWatchSampler cw = cwFor(acu);

        Path outDir = tmp.resolve("results");
        Path report = tmp.resolve("compare.html");
        int rc = new LazySweepRunner("c-1", rds, cw, cfg, outDir, report, Duration.ZERO).run();

        assertThat(rc).isZero();

        // Three run dirs, one per cartesian point — labels embed acu-drop-max=N.
        List<Path> runDirs = Files.list(outDir).sorted().toList();
        assertThat(runDirs).hasSize(3);
        for (Path d : runDirs) {
            assertThat(Files.exists(d.resolve("lazy-acu-summary.json"))).as(d.toString()).isTrue();
            assertThat(Files.exists(d.resolve("lazy-acu-trajectory.csv"))).as(d.toString()).isTrue();
            assertThat(Files.exists(d.resolve("lazy-acu-report.html"))).as(d.toString()).isTrue();
            assertThat(Files.readString(d.resolve("lazy-acu-summary.json")))
                    .contains("\"converged\":true");
        }

        // Compare HTML rendered with all three run labels.
        assertThat(Files.exists(report)).isTrue();
        String compareHtml = Files.readString(report);
        assertThat(compareHtml).contains("acu-drop-max=4");
        assertThat(compareHtml).contains("acu-drop-max=8");
        assertThat(compareHtml).contains("acu-drop-max=16");
        assertThat(compareHtml).contains("LAZY_WARMUP");

        // The cluster ends up restored to the original [2..64] band after the last RESTORE.
        assertThat(band.get().min()).isEqualTo(2.0);
        assertThat(band.get().max()).isEqualTo(64.0);
    }

    @Test
    void twoDimensionCartesianProducesFourLabeledRuns(@TempDir Path tmp) throws Exception {
        Path yaml = tmp.resolve("sweep.yaml");
        Files.writeString(yaml, """
                base:
                  acu-range-min: 1
                  acu-range-max: 256
                  settle-duration: 1s
                  phase-timeout: 5s
                matrix:
                  acu-warmed: [64, 128]
                  acu-drop-max: [4, 8]
                cooldown-between-runs: 0s
                """);
        SweepConfig cfg = SweepConfig.load(yaml);

        AtomicReference<AcuConfig> band = new AtomicReference<>();
        AtomicReference<Double> acu = new AtomicReference<>();
        RdsClient rds = snapConvergingRds(band, acu);
        CloudWatchSampler cw = cwFor(acu);

        Path outDir = tmp.resolve("results");
        Path report = tmp.resolve("compare.html");
        int rc = new LazySweepRunner("c-1", rds, cw, cfg, outDir, report, Duration.ZERO).run();

        assertThat(rc).isZero();

        List<Path> runDirs = Files.list(outDir).sorted().toList();
        assertThat(runDirs).hasSize(4);   // 2 × 2

        String compareHtml = Files.readString(report);
        // All four (warmed, drop-max) combinations should appear as labels.
        assertThat(compareHtml).contains("acu-warmed=64");
        assertThat(compareHtml).contains("acu-warmed=128");
        assertThat(compareHtml).contains("acu-drop-max=4");
        assertThat(compareHtml).contains("acu-drop-max=8");

        // Each run dir's summary records the band that came from its own params.
        long warmedAt64 = runDirs.stream()
                .filter(d -> {
                    try { return Files.readString(d.resolve("lazy-acu-summary.json"))
                            .contains("\"band_min\":64"); }
                    catch (Exception e) { return false; }
                }).count();
        assertThat(warmedAt64).isEqualTo(2);   // (warmed=64, drop=4) and (warmed=64, drop=8)
    }

    @Test
    void partialFailureSweepStillProducesCompareForRemainingRuns(@TempDir Path tmp)
            throws Exception {
        Path yaml = tmp.resolve("sweep.yaml");
        Files.writeString(yaml, """
                base:
                  acu-range-min: 1
                  acu-range-max: 256
                  acu-warmed: 128
                  settle-duration: 1s
                  phase-timeout: 5s
                matrix:
                  acu-drop-max: [4, 8, 16]
                cooldown-between-runs: 0s
                """);
        SweepConfig cfg = SweepConfig.load(yaml);

        // Mock that misbehaves for the 2nd run only. Run boundary is detected
        // by FLOOR's modifyCluster(rangeMin, rangeMin) call (the first modify
        // of each run). Once that fires for the bad run, ACU is pinned off-
        // target for the rest of that run so every gated phase times out.
        // (We can't use describeCluster as the boundary signal anymore: the
        // orchestrator now reads the live band on every poll, so describe is
        // called many times per run, not once.)
        AtomicReference<AcuConfig> band = new AtomicReference<>(new AcuConfig(2.0, 64.0));
        AtomicReference<Double> acu = new AtomicReference<>(8.0);
        AtomicInteger floorBoundaryCount = new AtomicInteger(0);   // 1-based run index
        AtomicReference<Boolean> badRunActive = new AtomicReference<>(false);
        AtomicInteger badRunIndex = new AtomicInteger(2);   // 1-based: run #2 fails
        RdsClient rds = new RdsClient() {
            @Override public AcuConfig describeCluster(String id) {
                return band.get();
            }
            @Override public String describeClusterStatus(String id) { return "available"; }
            @Override public void modifyCluster(String id, double min, double max) {
                // FLOOR sets band=[rangeMin, rangeMin]=[1,1]. That marks a new run.
                if (min == 1.0 && max == 1.0) {
                    int run = floorBoundaryCount.incrementAndGet();
                    badRunActive.set(run == badRunIndex.get());
                    if (badRunActive.get()) acu.set(999.0);
                }
                band.set(new AcuConfig(min, max));
                if (!badRunActive.get()) acu.set(min);
            }
            @Override public void modifyClusterFast(String id, double min, double max) {
                modifyCluster(id, min, max);
            }
            @Override public List<RdsEvent> describeRecentEvents(
                    String id, Duration window, List<String> categories) {
                return List.of();
            }
        };
        CloudWatchSampler cw = cwFor(acu);

        Path outDir = tmp.resolve("results");
        Path report = tmp.resolve("compare.html");
        int rc = new LazySweepRunner("c-1", rds, cw, cfg, outDir, report, Duration.ZERO).run();

        // Sweep returns 0 because ≥1 run succeeded (compare report was rendered).
        assertThat(rc).isZero();

        // All three subdirs were created (the failing run's summary still exists),
        // but the compare HTML should only include the two successful labels.
        List<Path> runDirs = Files.list(outDir).sorted().toList();
        assertThat(runDirs).hasSize(3);

        String compareHtml = Files.readString(report);
        // The bad run is acu-drop-max=8 (the 2nd cartesian point). Confirm the other
        // two labels are present and the failing one is absent from the compare table.
        assertThat(compareHtml).contains("acu-drop-max=4");
        assertThat(compareHtml).contains("acu-drop-max=16");
        // The failed-run label should not appear in the compare's run series. We
        // assert the per-run table row count = 2 by checking the absence of
        // 'acu-drop-max=8' as a label row in the rendered HTML's runs array.
        assertThat(compareHtml).doesNotContain("\"label\":\"acu-drop-max=8\"");

        // Confirm the bad run dir has a summary that recorded NOT_CONVERGED for at
        // least one gated phase (FLOOR, since its target=1 but ACU was pinned at 999).
        Path badRunDir = runDirs.stream()
                .filter(d -> d.getFileName().toString().contains("acu-drop-max_8"))
                .findFirst().orElseThrow();
        String badSummary = Files.readString(badRunDir.resolve("lazy-acu-summary.json"));
        assertThat(badSummary).contains("\"phase\":\"LAZY_FLOOR\"");
        assertThat(badSummary).contains("\"converged\":false");
    }

    @Test
    void invalidMatrixCombinationFailsBeforeAnyRun(@TempDir Path tmp) throws Exception {
        // User's real-world repro: an 8-point matrix where 2 points violate
        // LazyAcuParams' invariant. Default (no --skip-invalid): refuse to
        // start, no directories created, no AWS calls.
        Path yaml = tmp.resolve("sweep.yaml");
        Files.writeString(yaml, """
                base:
                  acu-range-max: 256
                  settle-duration: 1s
                  phase-timeout: 5s
                matrix:
                  acu-drop-max: [8, 16]
                  acu-range-min: [8, 16]
                  acu-warmed: [128, 256]
                cooldown-between-runs: 0s
                """);
        SweepConfig cfg = SweepConfig.load(yaml);
        Path outDir = tmp.resolve("results");
        Path report = tmp.resolve("compare.html");

        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(() ->
                new LazySweepRunner("c-1", explodingRds(), explodingCw(),
                        cfg, outDir, report, Duration.ZERO).run());

        assertThat(thrown).isNotNull();
        assertThat(thrown.getMessage()).contains("invalid combination");
        assertThat(thrown.getMessage()).contains("acu-drop-max must be in [acu-range-min, acu-warmed]");
        assertThat(thrown.getMessage()).contains("--skip-invalid");
        // outputDir must NOT have been created — refuse to start means refuse fully.
        assertThat(Files.exists(outDir)).isFalse();
    }

    @Test
    void skipInvalidFlagDropsBadPermutationsAndRunsTheRest(@TempDir Path tmp) throws Exception {
        // Same 8-point matrix; with skipInvalid=true, the runner drops the
        // 2 invalid points, logs them, and runs the other 6.
        Path yaml = tmp.resolve("sweep.yaml");
        Files.writeString(yaml, """
                base:
                  acu-range-max: 256
                  settle-duration: 1s
                  phase-timeout: 5s
                matrix:
                  acu-drop-max: [8, 16]
                  acu-range-min: [8, 16]
                  acu-warmed: [128, 256]
                cooldown-between-runs: 0s
                """);
        SweepConfig cfg = SweepConfig.load(yaml);

        // Stubs that snap-to-min so every gated phase converges immediately.
        AtomicReference<AcuConfig> band = new AtomicReference<>(new AcuConfig(2.0, 64.0));
        AtomicReference<Double> acu = new AtomicReference<>(8.0);
        RdsClient rds = new RdsClient() {
            @Override public AcuConfig describeCluster(String id) { return band.get(); }
            @Override public String describeClusterStatus(String id) { return "available"; }
            @Override public void modifyCluster(String id, double min, double max) {
                band.set(new AcuConfig(min, max));
                acu.set(min);
            }
            @Override public void modifyClusterFast(String id, double min, double max) { modifyCluster(id, min, max); }
            @Override public List<RdsEvent> describeRecentEvents(String id, Duration w, List<String> c) { return List.of(); }
        };
        CloudWatchSampler cw = cwFor(acu);

        Path outDir = tmp.resolve("results");
        Path report = tmp.resolve("compare.html");
        int rc = new LazySweepRunner("c-1", rds, cw, cfg, outDir, report,
                Duration.ZERO, /* skipInvalid */ true).run();

        assertThat(rc).isZero();
        // 8 expanded → 2 skipped → 6 actually run. Each valid run gets a subdir.
        List<Path> runDirs = Files.list(outDir).filter(Files::isDirectory).sorted().toList();
        assertThat(runDirs).hasSize(6);
        // Compare report is written and contains the surviving labels.
        assertThat(Files.exists(report)).isTrue();
    }

    private static RdsClient explodingRds() {
        return new RdsClient() {
            @Override public AcuConfig describeCluster(String id) { throw new AssertionError("must not run"); }
            @Override public String describeClusterStatus(String id) { throw new AssertionError("must not run"); }
            @Override public void modifyCluster(String id, double a, double b) { throw new AssertionError("must not run"); }
            @Override public void modifyClusterFast(String id, double a, double b) { throw new AssertionError("must not run"); }
            @Override public List<RdsEvent> describeRecentEvents(String id, Duration w, List<String> c) { throw new AssertionError("must not run"); }
        };
    }

    private static CloudWatchSampler explodingCw() {
        return new CloudWatchSampler() {
            @Override public OptionalDouble latestAcu(String id) { throw new AssertionError("must not run"); }
            @Override public OptionalDouble latestMetric(String id, String n, String s) { throw new AssertionError("must not run"); }
            @Override public Optional<TimestampedSample> latestAcuWithTimestamp(String id) { throw new AssertionError("must not run"); }
        };
    }
}
