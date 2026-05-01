package com.aurorawarmup.report;

import com.aurorawarmup.metrics.CsvRowWriter;
import com.aurorawarmup.metrics.Sample;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RunDataBuilderTest {

    @Test
    void buildsJsonWithRunsArrayAndSummary(@TempDir Path tmp) throws Exception {
        Path runDir = tmp.resolve("run-1");
        Files.createDirectories(runDir);
        Path csv = runDir.resolve("timeseries.csv");
        try (CsvRowWriter w = new CsvRowWriter(csv)) {
            w.writeHeader();
            w.writeRow(new Sample(
                    Instant.parse("2026-04-23T14:30:12Z"), 0L, "WARMUP_RAMP",
                    7.5, 1.0, 16.0, 4, 42.0, 2048.0, 12.3,
                    8, 8, 100L, 0L, 0L, 50.0, 1L, 5L, 10L, 0.5, 256L, 0.2, null));
            w.writeRow(new Sample(
                    Instant.parse("2026-04-23T14:30:13Z"), 1000L, "WARMUP_RAMP",
                    8.0, 1.0, 16.0, 5, 50.0, 1900.0, 14.0,
                    8, 8, 200L, 0L, 0L, 100.0, 2L, 7L, 12L, 0.55, 260L, 0.22, null));
        }
        Files.writeString(runDir.resolve("summary.json"),
                "{\"cluster_id\":\"c-1\",\"acu_min\":1.0,\"acu_max\":16.0,\"warmup_peak_sessions\":8}");

        ObjectMapper om = new ObjectMapper();
        JsonNode summary = om.readTree(Files.readString(runDir.resolve("summary.json")));
        String json = new RunDataBuilder().buildJson(
                List.of(runDir), List.of("test-run"), List.of(summary), null);

        // Should have escaped </ to <\/
        assertThat(json).doesNotContain("</");

        JsonNode root = om.readTree(json);
        assertThat(root.path("tool").asText()).contains("aurora-pg-warmup");
        assertThat(root.path("runs")).hasSize(1);
        JsonNode run = root.path("runs").get(0);
        assertThat(run.path("label").asText()).isEqualTo("test-run");
        assertThat(run.path("summary").path("cluster_id").asText()).isEqualTo("c-1");
        JsonNode ts = run.path("timeseries");
        assertThat(ts.path("x")).hasSize(2);
        assertThat(ts.path("acu").get(1).asDouble()).isEqualTo(8.0);
        assertThat(ts.path("targetSessions").get(0).asInt()).isEqualTo(8);
        assertThat(ts.path("queryThroughput").get(1).asDouble()).isEqualTo(100.0);
        assertThat(ts.path("p95Ms").get(1).asLong()).isEqualTo(7);
    }

    @Test
    void emptyCsvProducesEmptyArrays(@TempDir Path tmp) throws Exception {
        Path runDir = tmp.resolve("run-1");
        Files.createDirectories(runDir);
        Files.writeString(runDir.resolve("summary.json"), "{}");
        ObjectMapper om = new ObjectMapper();
        String json = new RunDataBuilder().buildJson(
                List.of(runDir), List.of("empty"), List.of(om.readTree("{}")), null);
        JsonNode ts = om.readTree(json).path("runs").get(0).path("timeseries");
        assertThat(ts.path("x")).isEmpty();
        assertThat(ts.path("acu")).isEmpty();
    }
}
