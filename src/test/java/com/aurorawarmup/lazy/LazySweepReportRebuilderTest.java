package com.aurorawarmup.lazy;

import com.aurorawarmup.config.ConfigException;
import com.aurorawarmup.config.SweepConfig;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LazySweepReportRebuilderTest {

    /**
     * Simulates the user's failure mode: a sweep with 4 cartesian points, of
     * which 3 finished cleanly (full artifacts on disk), 1 crashed mid-run
     * (dir exists but no summary), and 1 is altogether absent. The rebuilder
     * must emit a compare HTML covering only the 2 fully-present runs and
     * skip the rest with a warning.
     */
    @Test
    void rebuildsCompareReportFromPartialRunDirs() throws Exception {
        Path outputDir = Files.createTempDirectory("lazy-sweep-rebuild");
        Path yaml = writeSweepYaml(outputDir.resolve("sweep.yaml"));
        SweepConfig cfg = SweepConfig.load(yaml);

        // Matrix: acu-drop-max in [1, 4, 8, 32] => 4 cartesian points.
        // Layout the rebuilder will look for, matching LazySweepRunner naming:
        //   run-01-acu-drop-max=1        — present + complete
        //   run-02-acu-drop-max=4        — present + complete
        //   run-03-acu-drop-max=8        — present but missing summary (mid-run crash)
        //   run-04-acu-drop-max=32       — directory absent entirely
        createCompleteRun(outputDir, "run-01-acu-drop-max_1", 1.0);
        createCompleteRun(outputDir, "run-02-acu-drop-max_4", 4.0);
        createIncompleteRun(outputDir, "run-03-acu-drop-max_8");
        // run-04 omitted

        Path reportPath = outputDir.resolve("lazy-acu-compare.html");
        int rc = new LazySweepReportRebuilder(
                "test-cluster", cfg, outputDir, reportPath, /*skipInvalid=*/ false).run();
        assertThat(rc).isEqualTo(0);

        assertThat(Files.exists(reportPath)).isTrue();
        String html = Files.readString(reportPath);

        // Sweep-level metadata reconstructed from the YAML axes.
        assertThat(html).contains("\"cluster_id\":\"test-cluster\"");
        assertThat(html).contains("\"name\":\"acu_drop_max\"");
        // Only the two surviving labels are emitted.
        assertThat(html).contains("acu-drop-max=1");
        assertThat(html).contains("acu-drop-max=4");
        // Skipped ones must NOT appear in the report payload.
        assertThat(html).doesNotContain("\"label\":\"acu-drop-max=8\"");
        assertThat(html).doesNotContain("\"label\":\"acu-drop-max=32\"");
    }

    @Test
    void exitsNonZeroWhenNoRunDirsArePresent() throws Exception {
        Path outputDir = Files.createTempDirectory("lazy-sweep-rebuild-empty");
        Path yaml = writeSweepYaml(outputDir.resolve("sweep.yaml"));
        SweepConfig cfg = SweepConfig.load(yaml);

        Path reportPath = outputDir.resolve("lazy-acu-compare.html");
        int rc = new LazySweepReportRebuilder(
                "test-cluster", cfg, outputDir, reportPath, false).run();
        assertThat(rc).isEqualTo(1);
        assertThat(Files.exists(reportPath)).isFalse();
    }

    @Test
    void rejectsNonExistentOutputDir() throws Exception {
        Path tmp = Files.createTempDirectory("lazy-sweep-rebuild-cfg");
        Path yaml = writeSweepYaml(tmp.resolve("sweep.yaml"));
        SweepConfig cfg = SweepConfig.load(yaml);
        Path missing = tmp.resolve("does-not-exist");

        assertThatThrownBy(() ->
                new LazySweepReportRebuilder("test-cluster", cfg, missing,
                        tmp.resolve("out.html"), false).run())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--output-dir does not exist");
    }

    private static Path writeSweepYaml(Path target) throws Exception {
        Files.writeString(target,
                """
                base:
                  acu-range-min: 1
                  acu-range-max: 256
                  acu-warmed: 128
                  settle-duration: 10m
                  phase-timeout: 60m
                matrix:
                  acu-drop-max: [1, 4, 8, 32]
                cooldown-between-runs: 60s
                """);
        return target;
    }

    private static void createCompleteRun(Path parent, String subdir, double dropMax) throws Exception {
        Path dir = Files.createDirectories(parent.resolve(subdir));
        Files.writeString(dir.resolve("lazy-acu-summary.json"),
                "{\"cluster_id\":\"test-cluster\","
                + "\"original_band\":{\"min\":2,\"max\":64},"
                + "\"phases\":["
                + "{\"phase\":\"LAZY_FLOOR\",\"band_min\":1,\"band_max\":1,\"converged\":true,"
                +     "\"wall_clock_s\":40,\"final_acu\":1.0},"
                + "{\"phase\":\"LAZY_WARMUP\",\"band_min\":128,\"band_max\":256,\"converged\":true,"
                +     "\"wall_clock_s\":12,\"final_acu\":128.0},"
                + "{\"phase\":\"LAZY_DROP\",\"band_min\":1,\"band_max\":" + dropMax + ",\"converged\":true,"
                +     "\"wall_clock_s\":80,\"final_acu\":1.0}"
                + "]}");
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status\n" +
                "2026-04-29T12:00:00Z,0,LAZY_FLOOR,1.0,1.0,5.0,available\n");
    }

    private static void createIncompleteRun(Path parent, String subdir) throws Exception {
        Path dir = Files.createDirectories(parent.resolve(subdir));
        // trajectory exists but summary is missing — this is what a mid-run
        // crash produces in practice (summary is the LAST artifact written
        // by LazyAcuAdjustmentRunner.run()).
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status\n");
    }
}
