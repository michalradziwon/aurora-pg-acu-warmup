package com.aurorawarmup.metrics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ProgressLogger {

    private static final Logger LOG = LoggerFactory.getLogger(ProgressLogger.class);
    // 3-second cadence: tight enough that you can watch ramp transitions in real
    // time; loose enough that a 30-min run doesn't flood the log file.
    private static final long LOG_INTERVAL_MS = 3_000;

    private long lastLoggedElapsedMs = -1;

    public void maybeLog(Sample s) {
        long el = s.elapsedMs();
        if (el - lastLoggedElapsedMs < LOG_INTERVAL_MS && lastLoggedElapsedMs >= 0) return;
        lastLoggedElapsedMs = el;
        LOG.info("[t+{}s] phase={} target={} active={} " +
                        "completed={} failed={} failover_recovered={} " +
                        "throughput_persec={} p50_ms={} p95_ms={} p99_ms={} " +
                        "acu={} acu_min={} acu_max={} " +
                        "db_conn={} db_cpu_pct={} db_freeable_memory_mb={} " +
                        "runner_heap_pct={} runner_heap_mb={} runner_cpu_pct={} " +
                        "cluster_status={}",
                el / 1000, s.phase(), s.targetSessions(), s.activeSessions(),
                s.queriesCompleted(), s.queriesFailed(), s.failoverRecovered(),
                String.format("%.0f", s.queryThroughputPerSec()),
                s.queryLatencyP50Ms(), s.queryLatencyP95Ms(), s.queryLatencyP99Ms(),
                s.acuCurrent() == null ? "?" : String.format("%.2f", s.acuCurrent()),
                s.acuMinConfig() == null ? "?" : String.format("%.2f", s.acuMinConfig()),
                s.acuMaxConfig() == null ? "?" : String.format("%.2f", s.acuMaxConfig()),
                s.dbConnections() == null ? "?" : s.dbConnections(),
                s.dbCpuPct() == null ? "?" : String.format("%.0f", s.dbCpuPct()),
                s.dbFreeableMemoryMb() == null ? "?" : String.format("%.0f", s.dbFreeableMemoryMb()),
                String.format("%.0f", s.runnerHeapPct() * 100),
                s.runnerHeapMb(),
                String.format("%.0f", s.runnerCpuPct() * 100),
                s.clusterStatus() == null ? "?" : s.clusterStatus());
    }
}
