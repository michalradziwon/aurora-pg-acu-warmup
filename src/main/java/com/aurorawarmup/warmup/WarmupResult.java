package com.aurorawarmup.warmup;

import java.time.Duration;
import java.util.List;

/**
 * Outcome of a complete warmup run, suitable for serialization into
 * {@code summary.json} alongside the lifted {@code RunSummary} fields.
 *
 * <p>The two headline values:</p>
 * <ul>
 *   <li>{@link #warmupDuration} — the time it took to drive the cluster from
 *       {@code acu-min} to {@code acu-max} (null if the ramp ceiling was hit).</li>
 *   <li>{@link #minSustainSessions} — the smallest worker count observed to
 *       hold the cluster at max during the search-down phase. Null if the search
 *       wasn't run; 0 if even zero sessions held ACU at max.</li>
 * </ul>
 */
public record WarmupResult(
        boolean warmupConverged,
        Duration warmupDuration,
        Integer warmupPeakSessions,
        boolean warmupCapped,
        boolean searchDownExecuted,
        Integer minSustainSessions,
        boolean cloudWatchLagWarning,
        List<StepRow> stepHistory
) {}
