package com.aurorawarmup.metrics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class CsvRowWriterTest {

    @Test
    void headerLayoutMatchesNewPgSchema(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        try (CsvRowWriter w = new CsvRowWriter(csv)) {
            w.writeHeader();
        }
        String first = Files.readString(csv).split("\n", 2)[0];
        assertThat(first).isEqualTo(
                "timestamp,elapsed_ms,phase," +
                "acu_current,acu_min_config,acu_max_config," +
                "db_connections,db_cpu_pct,db_freeable_memory_mb,db_commit_latency_ms," +
                "target_sessions,active_sessions," +
                "queries_completed,queries_failed,failover_recovered," +
                "query_throughput_persec," +
                "query_latency_p50_ms,query_latency_p95_ms,query_latency_p99_ms," +
                "runner_heap_pct,runner_heap_mb,runner_cpu_pct,cluster_status");
    }

    @Test
    void writesRowFollowingHeaderOrder(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        Sample s = new Sample(
                Instant.parse("2026-04-23T14:30:12Z"), 1500L, "WARMUP_RAMP",
                7.5, 1.0, 16.0,
                4, 42.0, 2048.0, 12.3,
                8, 8,
                12345L, 7L, 1L,
                123.4,
                3L, 7L, 11L,
                0.55, 256L, 0.18, null);
        try (CsvRowWriter w = new CsvRowWriter(csv)) {
            w.writeHeader();
            w.writeRow(s);
        }
        String content = Files.readString(csv);
        String secondLine = content.split("\n")[1];
        assertThat(secondLine).startsWith(
                "2026-04-23T14:30:12Z,1500,WARMUP_RAMP,7.5,1.0,16.0,4,42.0,2048.0,12.3,8,8,12345,7,1,123.4,3,7,11,");
    }

    @Test
    void nullsRenderedAsEmptyFields(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        Sample s = new Sample(
                Instant.parse("2026-04-23T14:30:12Z"), 0L, "PREP_PRE_COOLDOWN",
                null, 1.0, 16.0,
                null, null, null, null,
                0, 0,
                0L, 0L, 0L,
                0.0,
                0L, 0L, 0L,
                0.0, 0L, 0.0, null);
        try (CsvRowWriter w = new CsvRowWriter(csv)) {
            w.writeHeader();
            w.writeRow(s);
        }
        String content = Files.readString(csv);
        assertThat(content).contains("PREP_PRE_COOLDOWN,,1.0,16.0,,,,,0,0,");
    }

    @Test
    void writesClusterStatusColumn() throws Exception {
        Path tmp = Files.createTempFile("csv-test", ".csv");
        try (CsvRowWriter w = new CsvRowWriter(tmp)) {
            w.writeHeader();
            Sample s = new Sample(
                    Instant.parse("2026-04-27T12:00:00Z"), 0L, "LAZY_FLOOR",
                    1.0, 1.0, 1.0,
                    null, null, null, null,
                    0, 0,
                    0L, 0L, 0L,
                    0.0, 0L, 0L, 0L,
                    0.0, 0L, 0.0,
                    "modifying");
            w.writeRow(s);
            w.flush();
        }
        String content = Files.readString(tmp);
        assertThat(content.lines().findFirst().orElseThrow()).endsWith(",cluster_status");
        assertThat(content.lines().skip(1).findFirst().orElseThrow()).endsWith(",modifying");
    }
}
