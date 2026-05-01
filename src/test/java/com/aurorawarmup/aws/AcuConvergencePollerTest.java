package com.aurorawarmup.aws;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AcuConvergencePollerTest {

    private static Clock advancingClock(AtomicReference<Instant> ref, Duration step) {
        return new Clock() {
            @Override public Instant instant() {
                Instant cur = ref.get();
                ref.set(cur.plus(step));
                return cur;
            }
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId z) { return this; }
        };
    }

    @Test
    void convergesAfterTwoConsecutiveInToleranceReadings() {
        Deque<OptionalDouble> readings = new ArrayDeque<>(List.of(
                OptionalDouble.of(5.0),    // far
                OptionalDouble.of(1.4),    // first in tolerance
                OptionalDouble.of(0.9)));  // second in tolerance -> converged
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-04-27T12:00:00Z"));
        Clock clock = advancingClock(now, Duration.ofSeconds(1));

        List<AcuConvergencePoller.Observation> trace = new ArrayList<>();
        AcuConvergencePoller poller = new AcuConvergencePoller(
                () -> readings.isEmpty() ? OptionalDouble.empty() : readings.pollFirst(),
                clock,
                Duration.ofMillis(0));   // no real sleep in tests

        AcuConvergencePoller.Result r = poller.pollUntilConverged(
                "TEST_PHASE", 1.0, Duration.ofMinutes(1), trace::add);

        assertThat(r.converged()).isTrue();
        assertThat(trace).hasSize(3);
    }

    @Test
    void timesOutWhenNeverConverges() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-04-27T12:00:00Z"));
        Clock clock = advancingClock(now, Duration.ofSeconds(30));   // each call advances 30s

        AcuConvergencePoller poller = new AcuConvergencePoller(
                () -> OptionalDouble.of(50.0),   // never close to target=1
                clock,
                Duration.ofMillis(0));

        AcuConvergencePoller.Result r = poller.pollUntilConverged(
                "TEST_PHASE", 1.0, Duration.ofSeconds(45), o -> {});
        assertThat(r.converged()).isFalse();
        assertThat(r.elapsed()).isGreaterThanOrEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void singleInToleranceFollowedByOutResetsCounter() {
        Deque<OptionalDouble> readings = new ArrayDeque<>(List.of(
                OptionalDouble.of(1.2),   // in
                OptionalDouble.of(5.0),   // out -> resets
                OptionalDouble.of(1.1),   // in
                OptionalDouble.of(0.7))); // in -> converged
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-04-27T12:00:00Z"));
        AcuConvergencePoller poller = new AcuConvergencePoller(
                () -> readings.isEmpty() ? OptionalDouble.empty() : readings.pollFirst(),
                advancingClock(now, Duration.ofSeconds(1)),
                Duration.ofMillis(0));

        assertThat(poller.pollUntilConverged("PH", 1.0, Duration.ofMinutes(1), o -> {}).converged())
                .isTrue();
        assertThat(readings).isEmpty();
    }
}
