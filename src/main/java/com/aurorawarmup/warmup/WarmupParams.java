package com.aurorawarmup.warmup;

import com.aurorawarmup.config.ConfigException;

import java.time.Duration;

/**
 * All knobs of the warmup state machine. The CLI builds one of these from flags;
 * defaults match the design spec.
 */
public record WarmupParams(
        int initialSessions,
        double multiplier,
        int maxSessions,
        Duration stepDuration,
        Duration prepTimeout,
        Duration cooldownTimeout,
        Duration dropBufferDuration,
        Duration intraStepCwPollInterval,
        double maxConvergeTolerance,
        int maxConvergeSamples,
        double dropTolerance,
        int dropSamples
) {
    public WarmupParams {
        if (initialSessions < 1) throw new ConfigException("--warmup-initial-sessions must be >= 1");
        if (multiplier <= 1.0) throw new ConfigException("--warmup-multiplier must be > 1.0 (got " + multiplier + ")");
        if (maxSessions < initialSessions) throw new ConfigException("--warmup-max-sessions must be >= initial");
        if (stepDuration.isZero() || stepDuration.isNegative())
            throw new ConfigException("--warmup-step-duration must be > 0");
        if (intraStepCwPollInterval.isZero() || intraStepCwPollInterval.isNegative())
            throw new ConfigException("intra-step CW poll interval must be > 0");
        if (maxConvergeTolerance <= 0) throw new ConfigException("--max-converge-tolerance must be > 0");
        if (maxConvergeSamples < 1) throw new ConfigException("--max-converge-samples must be >= 1");
        if (dropTolerance <= 0) throw new ConfigException("--drop-tolerance must be > 0");
        if (dropSamples < 1) throw new ConfigException("--drop-samples must be >= 1");
    }

    public static WarmupParams defaults() {
        return new WarmupParams(
                /* initialSessions */ 1,
                /* multiplier */ 2.0,
                /* maxSessions */ 256,
                /* stepDuration */ Duration.ofSeconds(30),
                /* prepTimeout */ Duration.ofMinutes(5),
                /* cooldownTimeout */ Duration.ofMinutes(5),
                /* dropBufferDuration */ Duration.ofSeconds(30),
                /* intraStepCwPollInterval */ Duration.ofSeconds(5),
                /* maxConvergeTolerance */ 0.25,
                /* maxConvergeSamples */ 2,
                /* dropTolerance */ 0.5,
                /* dropSamples */ 2);
    }
}
