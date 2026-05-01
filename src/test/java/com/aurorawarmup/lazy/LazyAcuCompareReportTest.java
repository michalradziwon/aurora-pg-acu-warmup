package com.aurorawarmup.lazy;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LazyAcuCompareReportTest {

    @Test
    void rendersComparisonAcrossTwoRunDirs() throws Exception {
        Path runA = createRun("run-a", "8.0", 47);
        Path runB = createRun("run-b", "16.0", 38);

        Path out = Files.createTempFile("lazy-compare", ".html");
        Path html = new LazyAcuCompareReport().write(
                List.of(runA, runB), List.of("drop-max=8", "drop-max=16"), out);

        assertThat(Files.exists(html)).isTrue();
        String content = Files.readString(html);
        assertThat(content).contains("drop-max=8");
        assertThat(content).contains("drop-max=16");
        // Per-run summaries reach the JSON.
        assertThat(content).contains("LAZY_WARMUP");
    }

    @Test
    void richContextProducesAxesHeadlinesAndShape() throws Exception {
        Path runA = createRun("run-a", "8.0", 47);
        Path runB = createRun("run-b", "16.0", 38);

        Path out = Files.createTempFile("lazy-compare-rich", ".html");
        LazyAcuCompareReport.SweepContext ctx = new LazyAcuCompareReport.SweepContext(
                "auriga-prod-pg-01", "sweep-2026-04-28", "drop-max scan",
                "2026-04-28T20:01:00Z", "2026-04-28T20:30:00Z",
                List.of(new LazyAcuCompareReport.SweepContext.Axis(
                        "acu-drop-max", List.of(8.0, 16.0))),
                List.of(java.util.Map.of("acu-drop-max", 8.0),
                        java.util.Map.of("acu-drop-max", 16.0)));
        Path html = new LazyAcuCompareReport().write(
                List.of(runA, runB), List.of("acu-drop-max=8", "acu-drop-max=16"), out, ctx);
        String content = Files.readString(html);

        // Sweep-level fields landed in the JSON.
        assertThat(content).contains("\"sweep_id\":\"sweep-2026-04-28\"");
        assertThat(content).contains("\"cluster_id\":\"auriga-prod-pg-01\"");
        assertThat(content).contains("\"started_at\":\"2026-04-28T20:01:00Z\"");
        // Axis name canonicalised from dash- to underscore- form.
        assertThat(content).contains("\"name\":\"acu_drop_max\"");
        // Per-run params canonicalised: dash->underscore + acu_ prefix stripped.
        assertThat(content).contains("\"drop_max\":8.0");
        assertThat(content).contains("\"drop_max\":16.0");
        // Per-run headlines computed from the summary.
        assertThat(content).contains("\"t_to_warmed\":12");
        assertThat(content).contains("\"all_converged\":true");
        // Shape is param (multi-value primary axis).
        assertThat(content).contains("\"shape\":\"param\"");
    }

    @Test
    void singleValueAxisIsClassifiedAsRepeated() throws Exception {
        Path runA = createRun("run-a", "8.0", 47);
        Path runB = createRun("run-b", "8.0", 49);

        Path out = Files.createTempFile("lazy-compare-rep", ".html");
        LazyAcuCompareReport.SweepContext ctx = new LazyAcuCompareReport.SweepContext(
                "c-1", "sweep-rep", "repeated", null, null,
                List.of(new LazyAcuCompareReport.SweepContext.Axis(
                        "acu-drop-max", List.of(8.0))),
                List.of(java.util.Map.of("acu-drop-max", 8.0),
                        java.util.Map.of("acu-drop-max", 8.0)));
        Path html = new LazyAcuCompareReport().write(
                List.of(runA, runB), List.of("acu-drop-max=8", "acu-drop-max=8"), out, ctx);
        String content = Files.readString(html);
        assertThat(content).contains("\"shape\":\"repeated\"");
    }

    private Path createRun(String name, String dropMax, int floorWallClock) throws Exception {
        Path dir = Files.createTempDirectory(name);
        Files.writeString(dir.resolve("lazy-acu-summary.json"),
                "{\"cluster_id\":\"c-1\",\"original_band\":{\"min\":2,\"max\":64},\"phases\":["
                + "{\"phase\":\"LAZY_FLOOR\",\"band_min\":1,\"band_max\":1,\"converged\":true,"
                +     "\"wall_clock_s\":" + floorWallClock + ",\"final_acu\":1.0},"
                + "{\"phase\":\"LAZY_WARMUP\",\"band_min\":128,\"band_max\":256,\"converged\":true,"
                +     "\"wall_clock_s\":12,\"final_acu\":128.0},"
                + "{\"phase\":\"LAZY_DROP\",\"band_min\":1,\"band_max\":" + dropMax + ",\"converged\":true,"
                +     "\"wall_clock_s\":80,\"final_acu\":1.0}"
                + "]}");
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status\n" +
                "2026-04-27T12:00:00Z,0,LAZY_FLOOR,1.0,1.0,5.0,available\n");
        return dir;
    }
}
