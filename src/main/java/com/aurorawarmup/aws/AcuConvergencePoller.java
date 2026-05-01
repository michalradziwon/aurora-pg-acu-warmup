package com.aurorawarmup.aws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalDouble;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Polls a CW-derived ACU source until two consecutive in-tolerance readings
 * are seen, or the timeout elapses. Extracted from {@code AcuPreparer.poll}
 * so the lazy-acu-adjustment mode can reuse the exact same convergence rule
 * without duplicating logic.
 */
public final class AcuConvergencePoller {

    private static final Logger LOG = LoggerFactory.getLogger(AcuConvergencePoller.class);
    public static final double TOLERANCE = 0.5;
    public static final int REQUIRED_CONSECUTIVE = 2;

    public record Observation(Instant timestamp, double acu) {}
    public record Result(boolean converged, Duration elapsed, Double lastReading) {}

    private final Supplier<OptionalDouble> reader;
    private final Clock clock;
    private final Duration pollInterval;

    public AcuConvergencePoller(Supplier<OptionalDouble> reader, Clock clock, Duration pollInterval) {
        this.reader = reader;
        this.clock = clock;
        this.pollInterval = pollInterval;
    }

    public Result pollUntilConverged(String phaseLabel, double target, Duration timeout,
                                     Consumer<Observation> sink) {
        return pollUntilConverged(phaseLabel, target, timeout, sink, () -> "");
    }

    public Result pollUntilConverged(String phaseLabel, double target, Duration timeout,
                                     Consumer<Observation> sink,
                                     Supplier<String> extraContext) {
        Instant start = clock.instant();
        int consecutive = 0;
        Double last = null;
        while (Duration.between(start, clock.instant()).compareTo(timeout) < 0) {
            OptionalDouble r = reader.get();
            String extra = safeExtra(extraContext);
            if (r.isPresent()) {
                double v = r.getAsDouble();
                last = v;
                sink.accept(new Observation(clock.instant(), v));
                boolean inTolerance = Math.abs(v - target) <= TOLERANCE;
                if (inTolerance) consecutive++; else consecutive = 0;
                LOG.info("phase={} polling acu={} target={} delta={} consecutive={}/{} elapsed={}s{}",
                        phaseLabel, String.format("%.2f", v), String.format("%.2f", target),
                        String.format("%+.2f", v - target),
                        consecutive, REQUIRED_CONSECUTIVE,
                        Duration.between(start, clock.instant()).toSeconds(),
                        extra.isEmpty() ? "" : " " + extra);
                if (inTolerance && consecutive >= REQUIRED_CONSECUTIVE) {
                    Instant end = clock.instant();
                    LOG.info("phase={} converged actual={} target={} elapsed={}s",
                            phaseLabel, String.format("%.2f", v), String.format("%.2f", target),
                            Duration.between(start, end).toSeconds());
                    return new Result(true, Duration.between(start, end), v);
                }
            } else {
                LOG.info("phase={} polling acu=<no-data> target={} elapsed={}s{}",
                        phaseLabel, String.format("%.2f", target),
                        Duration.between(start, clock.instant()).toSeconds(),
                        extra.isEmpty() ? "" : " " + extra);
            }
            if (pollInterval.toMillis() > 0) {
                try { Thread.sleep(pollInterval.toMillis()); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    LOG.info("phase={} polling interrupted", phaseLabel);
                    return new Result(false, Duration.between(start, clock.instant()), last);
                }
            }
        }
        Instant end = clock.instant();
        LOG.warn("phase={} timed out (did not converge to {})", phaseLabel, String.format("%.2f", target));
        return new Result(false, Duration.between(start, end), last);
    }

    private static String safeExtra(Supplier<String> extraContext) {
        if (extraContext == null) return "";
        try {
            String s = extraContext.get();
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }
}
