package com.aurorawarmup.warmup;

import com.aurorawarmup.aws.CloudWatchSampler.TimestampedSample;
import com.aurorawarmup.prep.AcuPreparer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Drives the warmup state machine end-to-end:
 *
 * <pre>
 *  PREP_PRE_COOLDOWN -> WARMUP_RAMP -> [SEARCH_DOWN] -> DROP_BUFFER -> COOLDOWN -> DONE
 * </pre>
 *
 * <p>Test seams are pure functional dependencies — {@link IntConsumer} and
 * {@link IntSupplier} for the session pool, a {@link Supplier} for the ACU
 * reader, plus an injectable {@link Clock} and {@link Sleeper}. The CLI
 * wires these to {@code SessionPool} and {@code CloudWatchSampler}.</p>
 */
public final class WarmupOrchestrator {

    private static final Logger LOG = LoggerFactory.getLogger(WarmupOrchestrator.class);

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration d) throws InterruptedException;

        Sleeper REAL = d -> Thread.sleep(d.toMillis());
    }

    private final String clusterId;
    private final double acuMin;
    private final double acuMax;
    private final WarmupParams params;
    private final IntConsumer setSessions;
    private final IntSupplier activeSessions;
    private final Supplier<Optional<TimestampedSample>> acuReader;
    private final AcuPreparer prep;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Consumer<StepRow> stepSink;
    private final Consumer<Phase> phaseListener;

    public WarmupOrchestrator(
            String clusterId,
            double acuMin,
            double acuMax,
            WarmupParams params,
            IntConsumer setSessions,
            IntSupplier activeSessions,
            Supplier<Optional<TimestampedSample>> acuReader,
            AcuPreparer prep,
            Clock clock,
            Sleeper sleeper,
            Consumer<StepRow> stepSink,
            Consumer<Phase> phaseListener) {
        this.clusterId = clusterId;
        this.acuMin = acuMin;
        this.acuMax = acuMax;
        this.params = params;
        this.setSessions = setSessions;
        this.activeSessions = activeSessions;
        this.acuReader = acuReader;
        this.prep = prep;
        this.clock = clock;
        this.sleeper = sleeper;
        this.stepSink = stepSink;
        this.phaseListener = phaseListener;
    }

    public WarmupResult run() throws InterruptedException {
        List<StepRow> steps = new ArrayList<>();
        int stepIndex = 0;

        // 1. PREP_PRE_COOLDOWN
        notifyPhase(Phase.PREP_PRE_COOLDOWN);
        LOG.info("phase=PREP_PRE_COOLDOWN target={} timeout={} (pin at acu-min, wait for convergence, restore band)",
                acuMin, params.prepTimeout());
        prep.cooldown(clusterId, acuMin, params.prepTimeout(), null, "PREP_PRE_COOLDOWN", row -> {});

        // 2. WARMUP_RAMP
        notifyPhase(Phase.WARMUP_RAMP);
        PhaseTransitionDetector atMax = PhaseTransitionDetector.atTarget(
                acuMax, params.maxConvergeTolerance(), params.maxConvergeSamples());
        Instant warmupStart = clock.instant();
        int currentSessions = params.initialSessions();
        boolean warmupConverged = false;
        boolean warmupCapped = false;
        Integer warmupPeak = null;
        while (true) {
            StepRow row = runStep(stepIndex++, Phase.WARMUP_RAMP, currentSessions, atMax);
            steps.add(row);
            if (atMax.hasFired()) {
                warmupConverged = true;
                warmupPeak = currentSessions;
                LOG.info("phase=WARMUP_RAMP converged at sessions={} (steps={})", currentSessions, stepIndex);
                break;
            }
            if (currentSessions >= params.maxSessions()) {
                warmupCapped = true;
                warmupPeak = currentSessions;
                LOG.warn("phase=WARMUP_RAMP ramp ceiling hit at sessions={}, ACU did not reach {}",
                        currentSessions, acuMax);
                break;
            }
            // ceil() so a fractional multiplier (e.g. 1.5) on currentSessions=1
            // advances to 2 instead of stalling at 1. min with maxSessions caps
            // the final step so we don't overshoot the user's --warmup-max-sessions.
            currentSessions = Math.min(
                    (int) Math.ceil(currentSessions * params.multiplier()),
                    params.maxSessions());
        }
        Duration warmupDuration = warmupConverged ? Duration.between(warmupStart, clock.instant()) : null;

        // 3. SEARCH_DOWN — only if warmup converged
        Integer minSustain = null;
        boolean searchDownExecuted = false;
        if (warmupConverged) {
            notifyPhase(Phase.SEARCH_DOWN);
            searchDownExecuted = true;
            PhaseTransitionDetector dropping = PhaseTransitionDetector.belowTarget(
                    acuMax, params.dropTolerance(), params.dropSamples());
            int prevHolding = currentSessions;
            while (currentSessions > 0) {
                currentSessions = Math.max(0, currentSessions / 2);
                StepRow row = runStep(stepIndex++, Phase.SEARCH_DOWN, currentSessions, dropping);
                steps.add(row);
                if (dropping.hasFired()) {
                    minSustain = prevHolding;
                    LOG.info("phase=SEARCH_DOWN ACU dropped at sessions={}, sustain floor={}",
                            currentSessions, minSustain);
                    break;
                }
                prevHolding = currentSessions;
            }
            if (minSustain == null) {
                minSustain = 0;
                LOG.info("phase=SEARCH_DOWN reached 0 sessions without ACU drop; sustain floor=0");
            }
        }

        // 4. DROP_BUFFER — drain workers FIRST, otherwise the load continues
        // through cooldown and ACU never converges to acu-min (production
        // observation: 256 active sessions still hammering during phase=COOLDOWN
        // led to "phase=cooldown timed out (did not converge to 1.0)").
        notifyPhase(Phase.DROP_BUFFER);
        setSessions.accept(0);
        LOG.info("phase=DROP_BUFFER drained pool to 0 sessions; sleeping {}", params.dropBufferDuration());
        sleeper.sleep(params.dropBufferDuration());

        // 5. COOLDOWN
        notifyPhase(Phase.COOLDOWN);
        LOG.info("phase=COOLDOWN target={} timeout={} (pin at acu-min, wait for convergence, restore band)",
                acuMin, params.cooldownTimeout());
        prep.cooldown(clusterId, acuMin, params.cooldownTimeout(), null, "COOLDOWN", row -> {});

        notifyPhase(Phase.DONE);

        boolean cwLag = atMax.freshSampleCount() < params.maxConvergeSamples();
        return new WarmupResult(
                warmupConverged,
                warmupDuration,
                warmupConverged ? warmupPeak : null,
                warmupCapped,
                searchDownExecuted,
                minSustain,
                cwLag,
                steps);
    }

    private StepRow runStep(int idx, Phase phase, int targetSessions, PhaseTransitionDetector detector)
            throws InterruptedException {
        setSessions.accept(targetSessions);
        Instant start = clock.instant();
        Instant end = start.plus(params.stepDuration());
        List<Double> values = new ArrayList<>();
        Double endAcu = null;
        while (clock.instant().isBefore(end)) {
            Duration toEnd = Duration.between(clock.instant(), end);
            Duration sleepFor = toEnd.compareTo(params.intraStepCwPollInterval()) < 0
                    ? toEnd : params.intraStepCwPollInterval();
            if (sleepFor.isZero() || sleepFor.isNegative()) break;
            sleeper.sleep(sleepFor);
            Optional<TimestampedSample> s = acuReader.get();
            if (s.isPresent()) {
                double v = s.get().value();
                values.add(v);
                endAcu = v;
                detector.observe(s.get().timestamp(), v);
            }
        }
        Double meanAcu = values.isEmpty() ? null
                : values.stream().mapToDouble(Double::doubleValue).average().getAsDouble();
        StepRow row = new StepRow(idx, phase, targetSessions, meanAcu, endAcu, start, params.stepDuration());
        if (stepSink != null) stepSink.accept(row);
        return row;
    }

    private void notifyPhase(Phase p) {
        if (phaseListener != null) phaseListener.accept(p);
    }
}
