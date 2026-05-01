package com.aurorawarmup.sweep;

import com.aurorawarmup.config.SweepConfig;
import com.aurorawarmup.metrics.CsvRowWriter;
import com.aurorawarmup.metrics.Sample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SweepRunnerTest {

    @Test
    void invokesExecutorPerInstanceAndWritesCompareReport(@TempDir Path tmp) throws Exception {
        SweepConfig cfg = new SweepConfig(
                Map.of(),
                Map.of("warmup-initial-sessions", List.of(1, 4)),
                Duration.ZERO);

        List<Map<String, Object>> calls = new ArrayList<>();
        SweepRunner.RunExecutor executor = (params, runDir) -> {
            calls.add(Map.copyOf(params));
            // Write minimal artifacts so the compare report has something to read
            Files.createDirectories(runDir);
            try (CsvRowWriter w = new CsvRowWriter(runDir.resolve("timeseries.csv"))) {
                w.writeHeader();
                w.writeRow(new Sample(Instant.parse("2026-04-23T14:30:12Z"), 0L, "TEST",
                        2.0, 1.0, 8.0, 1, 10.0, 4096.0, 1.0,
                        1, 1, 1L, 0L, 0L, 1.0, 0L, 0L, 0L, 0.1, 64L, 0.05, null));
            }
            int sessions = (int) params.get("warmup-initial-sessions");
            Files.writeString(runDir.resolve("summary.json"),
                    String.format("{\"warmup_initial_sessions\":%d,\"warmup_peak_sessions\":%d}", sessions, sessions));
            return 0;
        };

        Path output = tmp.resolve("sweep");
        Path report = output.resolve("compare.html");
        new SweepRunner(cfg, executor, Duration.ZERO, false)
                .run(output, report, List.of(), "test-sweep.yaml");

        assertThat(calls).hasSize(2);
        assertThat(calls.get(0)).containsEntry("warmup-initial-sessions", 1);
        assertThat(calls.get(1)).containsEntry("warmup-initial-sessions", 4);
        assertThat(Files.exists(report)).isTrue();
        String html = Files.readString(report);
        assertThat(html).contains("compare report");
    }

    @Test
    void stopsOnFirstFailureWhenStopOnFailure(@TempDir Path tmp) throws Exception {
        SweepConfig cfg = new SweepConfig(
                Map.of(),
                Map.of("acu-max", List.of(8, 16, 32)),
                Duration.ZERO);

        List<Map<String, Object>> calls = new ArrayList<>();
        SweepRunner.RunExecutor executor = (params, runDir) -> {
            calls.add(Map.copyOf(params));
            return 1; // failure
        };

        Path output = tmp.resolve("sweep");
        Path report = output.resolve("compare.html");
        new SweepRunner(cfg, executor, Duration.ZERO, true)
                .run(output, report, List.of(), null);

        // First run failed → stop immediately, don't run runs 2 or 3
        assertThat(calls).hasSize(1);
    }
}
