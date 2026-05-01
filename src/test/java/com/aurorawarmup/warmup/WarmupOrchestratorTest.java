package com.aurorawarmup.warmup;

import com.aurorawarmup.aws.CloudWatchSampler.TimestampedSample;
import com.aurorawarmup.prep.AcuPreparer;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WarmupOrchestratorTest {

    private static final WarmupParams SMALL = new WarmupParams(
            1, 2, 16,
            Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofMinutes(5),
            Duration.ofSeconds(30), Duration.ofSeconds(5),
            0.25, 2, 0.5, 2);

    @Test
    void warmupConvergesAndSearchDownReachesZero() throws Exception {
        // Model: cluster sits at acu=8 regardless of session count
        IntFunction<Double> acuFn = sessions -> 8.0;
        Fixture f = new Fixture(acuFn);

        WarmupOrchestrator o = new WarmupOrchestrator(
                "c-1", 1.0, 8.0, SMALL,
                f.active::set, f.active::get, f.cwReader, f.prep,
                f.clock, f.sleeper, f.steps::add, f.phases::add);

        WarmupResult r = o.run();

        assertThat(r.warmupConverged()).isTrue();
        assertThat(r.warmupCapped()).isFalse();
        assertThat(r.warmupPeakSessions()).isEqualTo(1);
        assertThat(r.warmupDuration()).isNotNull();
        assertThat(r.searchDownExecuted()).isTrue();
        assertThat(r.minSustainSessions()).isEqualTo(0);
        assertThat(f.phases).containsExactly(
                Phase.PREP_PRE_COOLDOWN, Phase.WARMUP_RAMP, Phase.SEARCH_DOWN,
                Phase.DROP_BUFFER, Phase.COOLDOWN, Phase.DONE);
        // PREP and COOLDOWN both call prep.cooldown(...) with target = acuMin
        verify(f.prep, atLeast(2)).cooldown(anyString(), anyDouble(), any(), any(), anyString(), any());
    }

    @Test
    void searchDownStopsAtFirstSessionCountThatDoesNotHold() throws Exception {
        // {sessions->acu}: 1→2, 2→8 → warmup peak at sessions=2; search-down 2→1 sees acu=2 → fires
        IntFunction<Double> acuFn = sessions -> {
            if (sessions <= 1) return 2.0;
            return 8.0;
        };
        Fixture f = new Fixture(acuFn);

        WarmupOrchestrator o = new WarmupOrchestrator(
                "c-1", 1.0, 8.0, SMALL,
                f.active::set, f.active::get, f.cwReader, f.prep,
                f.clock, f.sleeper, f.steps::add, f.phases::add);

        WarmupResult r = o.run();

        assertThat(r.warmupConverged()).isTrue();
        assertThat(r.warmupPeakSessions()).isEqualTo(2);
        assertThat(r.searchDownExecuted()).isTrue();
        assertThat(r.minSustainSessions()).isEqualTo(2); // last value that held = the warmup peak
    }

    @Test
    void rampCeilingHitWhenAcuNeverReachesMax() throws Exception {
        // ACU caps at 5; acuMax=8; ramp will hit max-sessions ceiling
        IntFunction<Double> acuFn = sessions -> Math.min((double) sessions, 5.0);
        Fixture f = new Fixture(acuFn);

        WarmupOrchestrator o = new WarmupOrchestrator(
                "c-1", 1.0, 8.0, SMALL,
                f.active::set, f.active::get, f.cwReader, f.prep,
                f.clock, f.sleeper, f.steps::add, f.phases::add);

        WarmupResult r = o.run();

        assertThat(r.warmupConverged()).isFalse();
        assertThat(r.warmupCapped()).isTrue();
        assertThat(r.warmupDuration()).isNull();
        assertThat(r.searchDownExecuted()).isFalse();
        assertThat(r.minSustainSessions()).isNull();
        assertThat(f.phases).containsExactly(
                Phase.PREP_PRE_COOLDOWN, Phase.WARMUP_RAMP,
                Phase.DROP_BUFFER, Phase.COOLDOWN, Phase.DONE);
    }

    @Test
    void fractionalMultiplierRoundsUp() throws Exception {
        // 1.5x ramp: 1 -> 2 -> 3 -> 5 -> 8 -> 12 ... (ceil(prev * 1.5)).
        // ACU stays at 4 until sessions >= 4, then jumps to 8 to converge.
        IntFunction<Double> acuFn = sessions -> sessions >= 4 ? 8.0 : 4.0;
        Fixture f = new Fixture(acuFn);
        WarmupParams p15 = new WarmupParams(
                1, 1.5, 16,                                   // <-- multiplier 1.5
                Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofMinutes(5),
                Duration.ofSeconds(30), Duration.ofSeconds(5),
                0.25, 2, 0.5, 2);

        WarmupOrchestrator o = new WarmupOrchestrator(
                "c-1", 1.0, 8.0, p15,
                f.active::set, f.active::get, f.cwReader, f.prep,
                f.clock, f.sleeper, f.steps::add, f.phases::add);

        WarmupResult r = o.run();

        assertThat(r.warmupConverged()).isTrue();
        // Ramp visited: 1, 2, 3, 5 — 5 is the first step where acu fires (sessions>=4 -> acu=8).
        // The peak should be the value the ramp ended on, which is 5 (ceil(3*1.5)=5).
        assertThat(r.warmupPeakSessions()).isEqualTo(5);
    }

    @Test
    void stepHistoryIsRecordedForBothPhases() throws Exception {
        IntFunction<Double> acuFn = sessions -> 8.0;
        Fixture f = new Fixture(acuFn);

        WarmupOrchestrator o = new WarmupOrchestrator(
                "c-1", 1.0, 8.0, SMALL,
                f.active::set, f.active::get, f.cwReader, f.prep,
                f.clock, f.sleeper, f.steps::add, f.phases::add);

        WarmupResult r = o.run();

        assertThat(r.stepHistory()).isNotEmpty();
        assertThat(r.stepHistory()).extracting(StepRow::phase)
                .contains(Phase.WARMUP_RAMP, Phase.SEARCH_DOWN);
        // step indices monotonic
        for (int i = 1; i < r.stepHistory().size(); i++) {
            assertThat(r.stepHistory().get(i).stepIndex())
                    .isEqualTo(r.stepHistory().get(i - 1).stepIndex() + 1);
        }
    }

    /** All the fakes wired together for one orchestrator run. */
    private static final class Fixture {
        final AtomicInteger active = new AtomicInteger(0);
        final FakeClock clock = new FakeClock(Instant.parse("2026-04-23T14:30:00Z"));
        final FakeSleeper sleeper = new FakeSleeper(clock);
        final FakeAcuReader cwReader;
        final AcuPreparer prep = mock(AcuPreparer.class);
        final List<StepRow> steps = new ArrayList<>();
        final List<Phase> phases = new ArrayList<>();

        Fixture(IntFunction<Double> acuFn) {
            this.cwReader = new FakeAcuReader(active::get, acuFn);
        }
    }

    private static final class FakeClock extends Clock {
        private Instant now;
        FakeClock(Instant start) { this.now = start; }
        void advance(Duration d) { now = now.plus(d); }
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
    }

    private static final class FakeSleeper implements WarmupOrchestrator.Sleeper {
        private final FakeClock clock;
        FakeSleeper(FakeClock clock) { this.clock = clock; }
        @Override public void sleep(Duration d) { clock.advance(d); }
    }

    /**
     * Returns acu = {@code acuFn(currentSessions)} on every call, with a unique timestamp
     * per call so the orchestrator's PhaseTransitionDetector counts every poll as fresh.
     * Real CW dedup behavior is exercised in {@code PhaseTransitionDetectorTest}.
     */
    private static final class FakeAcuReader implements Supplier<Optional<TimestampedSample>> {
        private final IntSupplier sessions;
        private final IntFunction<Double> acuFn;
        private long callCount = 0;

        FakeAcuReader(IntSupplier sessions, IntFunction<Double> acuFn) {
            this.sessions = sessions;
            this.acuFn = acuFn;
        }
        @Override
        public Optional<TimestampedSample> get() {
            Instant ts = Instant.ofEpochSecond(60L * (++callCount));
            return Optional.of(new TimestampedSample(ts, acuFn.apply(sessions.getAsInt())));
        }
    }
}
