package com.aurorawarmup.warmup;

import java.time.Duration;
import java.time.Instant;

/**
 * One row of {@code summary.json}'s {@code step_history} array — the per-step
 * record of what session count was applied, how the cluster's ACU responded,
 * and how long the step took.
 */
public record StepRow(
        int stepIndex,
        Phase phase,
        int targetSessions,
        Double meanAcuDuringStep,
        Double endAcu,
        Instant startedAt,
        Duration duration
) {}
