package com.aurorawarmup.lazy;

import com.aurorawarmup.metrics.DbReading;

import java.time.Instant;

/**
 * One row of the per-poll trajectory captured during a {@code lazy-acu-adjustment}
 * run. Sits alongside {@link com.aurorawarmup.aws.AcuConvergencePoller.Observation}
 * — the orchestrator builds these in parallel during the per-poll sink so that
 * the report has a richer (per-poll, not just per-phase) view of what Aurora
 * was doing: ACU, configured band, cluster status, and DB-side context.
 *
 * <p>Any field can be null/NaN if its source was unavailable at poll time
 * (CloudWatch hiccup, Performance Insights disabled, RDS describe failed).</p>
 */
public record LazyTrajectoryRow(
        Instant timestamp,
        Double acu,
        double bandMin,
        double bandMax,
        String clusterStatus,
        DbReading db) {}
