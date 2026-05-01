package com.aurorawarmup.lazy;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class LazyAcuReportTest {

    @Test
    void rendersHtmlWithSummaryAndTrajectory() throws Exception {
        Path dir = Files.createTempDirectory("lazy-report");
        Files.writeString(dir.resolve("lazy-acu-summary.json"),
                "{\"cluster_id\":\"c-1\",\"original_band\":{\"min\":2,\"max\":64}," +
                "\"phases\":[{\"phase\":\"LAZY_FLOOR\",\"band_min\":1,\"band_max\":1," +
                "\"converged\":true,\"wall_clock_s\":47,\"final_acu\":1.0}]}");
        // Old short-format CSV — must still be tolerated for forward compat.
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status\n" +
                "2026-04-27T12:00:00Z,0,LAZY_FLOOR,1.0,1.0,5.0,available\n" +
                "2026-04-27T12:00:01Z,1,LAZY_FLOOR,1.0,1.0,1.2,modifying\n");

        Path html = new LazyAcuReport().write(dir, "c-1", "test-run");
        assertThat(Files.exists(html)).isTrue();
        String content = Files.readString(html);
        assertThat(content).contains("LAZY_FLOOR");
        assertThat(content).contains("test-run");
        // Trajectory is rendered as array of row objects.
        assertThat(content).contains("\"acu_observed\"");
        assertThat(content).contains("\"elapsed_s\"");
    }

    @Test
    void rendersExtendedTrajectoryColumnsAsRowObjects() throws Exception {
        // The redesigned report consumes trajectory as an array of row
        // objects (not parallel arrays). Each row carries band, status, and
        // DB-side context (db_conn, db_cpu_pct, db_freeable_memory_mb,
        // db_load, commit_latency_ms). active_transactions was removed
        // (Aurora MySQL-only metric); CSVs containing it still parse via
        // the header-name-based column mapping.
        Path dir = Files.createTempDirectory("lazy-report");
        Files.writeString(dir.resolve("lazy-acu-summary.json"),
                "{\"cluster_id\":\"c-1\",\"original_band\":{\"min\":2,\"max\":64}," +
                "\"phases\":[{\"phase\":\"LAZY_WARMUP\",\"band_min\":4,\"band_max\":256," +
                "\"converged\":true,\"wall_clock_s\":92,\"final_acu\":4.0}]}");
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status,"
                        + "db_conn,db_cpu_pct,db_freeable_memory_mb,db_load,db_commit_latency_ms\n"
                        + "2026-04-27T12:00:00Z,0,LAZY_WARMUP,4.0,256.0,1.5,modifying,73,42.5,512.0,0.18,1.5\n"
                        + "2026-04-27T12:00:03Z,3,LAZY_WARMUP,4.0,256.0,4.0,available,75,55.0,480.0,,1.6\n");

        Path html = new LazyAcuReport().write(dir, "c-1", "warmup-run");
        String content = Files.readString(html);
        // Per-row keys present in the embedded JSON.
        assertThat(content).contains("\"db_conn\":73");
        assertThat(content).contains("\"db_cpu_pct\":42.5");
        assertThat(content).contains("\"db_freeable_memory_mb\":512.0");
        assertThat(content).contains("\"db_load\":0.18");
        assertThat(content).contains("\"commit_latency_ms\":1.5");
        assertThat(content).contains("\"band_min\":4.0");
        assertThat(content).contains("\"band_max\":256.0");
        // active_transactions is no longer emitted.
        assertThat(content).doesNotContain("\"active_transactions\"");
        // PI-disabled cells render as null on the second row.
        assertThat(content).contains("\"db_load\":null");
    }

    @Test
    void legacyCsvWithActiveTransactionsColumnStillParsesCommitLatencyCorrectly() throws Exception {
        // Older runs may have the deprecated active_transactions column in
        // their CSV. The header-name-based column mapping must still align
        // db_commit_latency_ms correctly even when that obsolete column sits
        // in the middle.
        Path dir = Files.createTempDirectory("lazy-report-legacy");
        Files.writeString(dir.resolve("lazy-acu-summary.json"),
                "{\"cluster_id\":\"c-1\",\"original_band\":{\"min\":2,\"max\":64},\"phases\":[]}");
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status,"
                        + "db_conn,db_cpu_pct,db_freeable_memory_mb,db_load,active_transactions,db_commit_latency_ms\n"
                        + "2026-04-27T12:00:00Z,0,LAZY_FLOOR,1.0,1.0,1.0,available,10,5.0,1024.0,0.18,3.2,2.5\n");
        Path html = new LazyAcuReport().write(dir, "c-1", "legacy-csv");
        String content = Files.readString(html);
        // commit_latency_ms picks up 2.5, NOT 3.2 (the active_transactions value
        // — which would happen if the parser used positional indexes).
        assertThat(content).contains("\"commit_latency_ms\":2.5");
        // active_transactions is silently dropped from the JSON output.
        assertThat(content).doesNotContain("\"active_transactions\"");
    }

    @Test
    void includesParamsAndMetaWhenProvided() throws Exception {
        // The new template wants params and meta to populate the headline
        // strip's sublabels and the run-metadata details. Both should appear
        // in the embedded JSON when supplied.
        Path dir = Files.createTempDirectory("lazy-report-meta");
        Files.writeString(dir.resolve("lazy-acu-summary.json"),
                "{\"cluster_id\":\"c-1\",\"original_band\":{\"min\":2,\"max\":64}," +
                "\"phases\":[{\"phase\":\"LAZY_FLOOR\",\"band_min\":1,\"band_max\":1," +
                "\"converged\":true,\"wall_clock_s\":47,\"final_acu\":1.0}]}");
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status,"
                        + "db_conn,db_cpu_pct,db_freeable_memory_mb,db_load,db_commit_latency_ms\n"
                        + "2026-04-27T12:00:00Z,0,LAZY_FLOOR,1.0,1.0,1.0,available,12,8.0,1024.0,0.05,0.9\n");

        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("range_min", 1.0);
        params.put("range_max", 256.0);
        params.put("warmed", 4.0);
        params.put("drop_max", 32.0);
        params.put("phase_timeout", "10m");
        params.put("settle_duration", "60s");

        java.util.Map<String, Object> meta = new java.util.LinkedHashMap<>();
        meta.put("started_at", "2026-04-28T20:01:00Z");
        meta.put("finished_at", "2026-04-28T20:07:49Z");
        meta.put("region", "us-east-1");

        Path html = new LazyAcuReport().write(dir, "c-1", "labelled-run", params, meta);
        String content = Files.readString(html);
        assertThat(content).contains("\"params\"");
        assertThat(content).contains("\"phase_timeout\":\"10m\"");
        assertThat(content).contains("\"settle_duration\":\"60s\"");
        assertThat(content).contains("\"meta\"");
        assertThat(content).contains("\"region\":\"us-east-1\"");
        // pi_enabled is inferred from trajectory data — we have non-null db_load,
        // so this should be true even though not explicitly set.
        assertThat(content).contains("\"pi_enabled\":true");
    }

    @Test
    void inferredPiEnabledFalseWhenAllPiColumnsNull() throws Exception {
        Path dir = Files.createTempDirectory("lazy-report-no-pi");
        Files.writeString(dir.resolve("lazy-acu-summary.json"),
                "{\"cluster_id\":\"c-1\",\"original_band\":{\"min\":2,\"max\":64},\"phases\":[]}");
        Files.writeString(dir.resolve("lazy-acu-trajectory.csv"),
                "ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status,"
                        + "db_conn,db_cpu_pct,db_freeable_memory_mb,db_load,db_commit_latency_ms\n"
                        + "2026-04-27T12:00:00Z,0,LAZY_FLOOR,1.0,1.0,1.0,available,12,8.0,1024.0,,0.9\n");
        Path html = new LazyAcuReport().write(dir, "c-1", "no-pi", java.util.Map.of(), java.util.Map.of());
        String content = Files.readString(html);
        assertThat(content).contains("\"pi_enabled\":false");
    }
}
