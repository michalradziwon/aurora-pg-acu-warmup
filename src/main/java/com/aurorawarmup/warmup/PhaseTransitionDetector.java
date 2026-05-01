package com.aurorawarmup.warmup;

import java.time.Instant;

/**
 * Counts consecutive "fresh" CloudWatch ACU samples that satisfy a target
 * condition, deduplicating by CW timestamp so that an orchestrator polling
 * faster than CW's 60-second granularity doesn't double-count the same
 * underlying datapoint.
 *
 * <p>Two factory methods cover the two transitions in the warmup state machine:
 * {@link #atTarget atTarget} for "ACU has reached acu-max" and
 * {@link #belowTarget belowTarget} for "ACU has dropped off acu-max".</p>
 *
 * <p>Stateful — one instance per detection. Not thread-safe; callers serialize.</p>
 */
public final class PhaseTransitionDetector {

    private enum Mode { AT_TARGET, BELOW_TARGET }

    private final double targetValue;
    private final double tolerance;
    private final int requiredSamples;
    private final Mode mode;

    private Instant lastSampleTimestamp;
    private int consecutive = 0;
    private int freshSampleCount = 0;

    private PhaseTransitionDetector(double targetValue, double tolerance, int requiredSamples, Mode mode) {
        this.targetValue = targetValue;
        this.tolerance = tolerance;
        this.requiredSamples = requiredSamples;
        this.mode = mode;
    }

    /** Fires when {@code |value - target| <= tolerance} for {@code samples} consecutive fresh datapoints. */
    public static PhaseTransitionDetector atTarget(double target, double tolerance, int samples) {
        return new PhaseTransitionDetector(target, tolerance, samples, Mode.AT_TARGET);
    }

    /** Fires when {@code value < target - tolerance} for {@code samples} consecutive fresh datapoints. */
    public static PhaseTransitionDetector belowTarget(double target, double dropTolerance, int samples) {
        return new PhaseTransitionDetector(target, dropTolerance, samples, Mode.BELOW_TARGET);
    }

    /**
     * Observe one CW datapoint. Returns whether the detector has fired
     * (consecutive count has reached {@code requiredSamples}). A repeated
     * timestamp is ignored — neither the consecutive count nor the
     * freshSampleCount changes. Subsequent calls after firing keep returning
     * true while consecutive remains at threshold.
     */
    public boolean observe(Instant cwTimestamp, double value) {
        if (cwTimestamp.equals(lastSampleTimestamp)) {
            return consecutive >= requiredSamples;
        }
        lastSampleTimestamp = cwTimestamp;
        freshSampleCount++;
        if (matches(value)) consecutive++;
        else consecutive = 0;
        return consecutive >= requiredSamples;
    }

    public boolean hasFired() { return consecutive >= requiredSamples; }
    public int freshSampleCount() { return freshSampleCount; }

    private boolean matches(double v) {
        return mode == Mode.AT_TARGET
                ? Math.abs(v - targetValue) <= tolerance
                : v < targetValue - tolerance;
    }
}
