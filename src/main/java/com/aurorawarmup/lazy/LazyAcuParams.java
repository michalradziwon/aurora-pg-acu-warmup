package com.aurorawarmup.lazy;

import com.aurorawarmup.config.ConfigException;

import java.time.Duration;

/**
 * Validated parameters for the {@code lazy-acu-adjustment} subcommand.
 *
 * <p>Constraints:
 * <ul>
 *   <li>{@code rangeMin > 0}</li>
 *   <li>{@code rangeMin < rangeMax} (mode requires room to move; degenerate range rejected)</li>
 *   <li>{@code rangeMin <= warmed <= rangeMax}</li>
 *   <li>{@code rangeMin <= dropMax <= warmed}</li>
 *   <li>{@code settleDuration > 0}, {@code phaseTimeout > 0}</li>
 * </ul>
 */
public record LazyAcuParams(
        double rangeMin,
        double rangeMax,
        double warmed,
        double dropMax,
        Duration settleDuration,
        Duration phaseTimeout) {

    public LazyAcuParams {
        if (rangeMin <= 0) {
            throw new ConfigException("acu-range-min must be > 0 (got " + rangeMin + ")");
        }
        if (rangeMin >= rangeMax) {
            throw new ConfigException(
                    "acu-range-min must be < acu-range-max (got min=" + rangeMin + " max=" + rangeMax + ")");
        }
        if (warmed < rangeMin || warmed > rangeMax) {
            throw new ConfigException(
                    "acu-warmed must be in [acu-range-min, acu-range-max] (got warmed=" + warmed
                            + " range=[" + rangeMin + ".." + rangeMax + "])");
        }
        if (dropMax < rangeMin || dropMax > warmed) {
            throw new ConfigException(
                    "acu-drop-max must be in [acu-range-min, acu-warmed] (got drop-max=" + dropMax
                            + " range=[" + rangeMin + ".." + warmed + "])");
        }
        if (settleDuration == null || settleDuration.isZero() || settleDuration.isNegative()) {
            throw new ConfigException("settle-duration must be > 0 (got " + settleDuration + ")");
        }
        if (phaseTimeout == null || phaseTimeout.isZero() || phaseTimeout.isNegative()) {
            throw new ConfigException("phase-timeout must be > 0 (got " + phaseTimeout + ")");
        }
    }
}
