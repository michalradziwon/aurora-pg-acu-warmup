package com.aurorawarmup.lazy;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.AcuConvergencePoller;

import java.time.Duration;
import java.util.List;

/**
 * Outcome of a {@code lazy-acu-adjustment} run. Each phase contributes one
 * {@link PhaseRow}; the orchestrator records SETTLE's elapsed wall-clock and
 * the final observed ACU there. {@code originalBand} captures what the cluster
 * was set to before the run started, so the summary can document the restore.
 *
 * <p>{@code observations} is the per-poll ACU trace for that phase — fed
 * through the {@link com.aurorawarmup.aws.AcuConvergencePoller} sink and
 * serialised to {@code lazy-acu-trajectory.csv} by the runner.</p>
 */
public record LazyAcuResult(
        AcuConfig originalBand,
        List<PhaseRow> phases) {

    public record PhaseRow(
            LazyPhase phase,
            double bandMin,
            double bandMax,
            boolean converged,
            Duration wallClock,
            Double finalAcu,
            List<AcuConvergencePoller.Observation> observations,
            List<LazyTrajectoryRow> trajectory) {

        /** Back-compat constructor: existing callers (and tests) that don't supply a richer trajectory get an empty one. */
        public PhaseRow(LazyPhase phase, double bandMin, double bandMax,
                        boolean converged, Duration wallClock, Double finalAcu,
                        List<AcuConvergencePoller.Observation> observations) {
            this(phase, bandMin, bandMax, converged, wallClock, finalAcu, observations, List.of());
        }
    }
}
