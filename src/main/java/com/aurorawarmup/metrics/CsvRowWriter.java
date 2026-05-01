package com.aurorawarmup.metrics;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class CsvRowWriter implements AutoCloseable {

    public static final String HEADER =
            "timestamp,elapsed_ms,phase," +
            "acu_current,acu_min_config,acu_max_config," +
            "db_connections,db_cpu_pct,db_freeable_memory_mb,db_commit_latency_ms," +
            "target_sessions,active_sessions," +
            "queries_completed,queries_failed,failover_recovered," +
            "query_throughput_persec," +
            "query_latency_p50_ms,query_latency_p95_ms,query_latency_p99_ms," +
            "runner_heap_pct,runner_heap_mb,runner_cpu_pct,cluster_status";

    private final BufferedWriter w;

    public CsvRowWriter(Path path) throws IOException {
        Files.createDirectories(path.getParent() == null ? Path.of(".") : path.getParent());
        this.w = Files.newBufferedWriter(path);
    }

    public void writeHeader() throws IOException { w.write(HEADER); w.newLine(); }

    public void writeRow(Sample s) throws IOException {
        StringBuilder sb = new StringBuilder(220);
        sb.append(s.timestamp()).append(',')
          .append(s.elapsedMs()).append(',')
          .append(s.phase()).append(',')
          .append(opt(s.acuCurrent())).append(',')
          .append(opt(s.acuMinConfig())).append(',')
          .append(opt(s.acuMaxConfig())).append(',')
          .append(opt(s.dbConnections())).append(',')
          .append(opt(s.dbCpuPct())).append(',')
          .append(opt(s.dbFreeableMemoryMb())).append(',')
          .append(opt(s.dbCommitLatencyMs())).append(',')
          .append(s.targetSessions()).append(',')
          .append(s.activeSessions()).append(',')
          .append(s.queriesCompleted()).append(',')
          .append(s.queriesFailed()).append(',')
          .append(s.failoverRecovered()).append(',')
          .append(s.queryThroughputPerSec()).append(',')
          .append(s.queryLatencyP50Ms()).append(',')
          .append(s.queryLatencyP95Ms()).append(',')
          .append(s.queryLatencyP99Ms()).append(',')
          .append(s.runnerHeapPct()).append(',')
          .append(s.runnerHeapMb()).append(',')
          .append(s.runnerCpuPct()).append(',')
          .append(opt(s.clusterStatus()));
        w.write(sb.toString()); w.newLine();
    }

    public void flush() throws IOException { w.flush(); }

    @Override public void close() throws IOException { w.close(); }

    private static String opt(Object o) { return o == null ? "" : o.toString(); }
}
