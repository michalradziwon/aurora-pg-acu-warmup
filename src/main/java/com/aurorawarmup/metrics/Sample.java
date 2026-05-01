package com.aurorawarmup.metrics;

import java.time.Instant;

/**
 * One 1-second row of {@code timeseries.csv} for the aurora-pg-warmup tool.
 * Nullable numeric fields represent "metric unavailable this sample" and render
 * as empty in the CSV.
 */
public record Sample(
        Instant timestamp,
        long elapsedMs,
        String phase,
        // CloudWatch / Aurora cluster
        Double acuCurrent,
        Double acuMinConfig,
        Double acuMaxConfig,
        Integer dbConnections,
        Double dbCpuPct,
        Double dbFreeableMemoryMb,
        Double dbCommitLatencyMs,
        // Session pool
        int targetSessions,
        int activeSessions,
        // Query counters / throughput / latency
        long queriesCompleted,
        long queriesFailed,
        long failoverRecovered,
        double queryThroughputPerSec,
        long queryLatencyP50Ms,
        long queryLatencyP95Ms,
        long queryLatencyP99Ms,
        // Test runner JVM
        double runnerHeapPct,
        long runnerHeapMb,
        double runnerCpuPct,
        // Cluster control-plane status (e.g. "available", "modifying"). Null when unread.
        String clusterStatus
) {}
