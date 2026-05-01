package com.aurorawarmup.warmup;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class PhaseTransitionDetectorTest {

    private static final Instant T = Instant.parse("2026-04-23T14:30:00Z");

    @Test
    void atTargetFiresAfterRequiredConsecutiveFreshSamples() {
        PhaseTransitionDetector d = PhaseTransitionDetector.atTarget(8.0, 0.25, 2);
        assertThat(d.observe(T, 7.0)).isFalse();
        assertThat(d.observe(T.plusSeconds(60), 8.0)).isFalse();   // 1 match
        assertThat(d.observe(T.plusSeconds(120), 8.1)).isTrue();   // 2 matches → fires
    }

    @Test
    void duplicateTimestampsDoNotCountTwice() {
        PhaseTransitionDetector d = PhaseTransitionDetector.atTarget(8.0, 0.25, 2);
        assertThat(d.observe(T, 8.0)).isFalse();             // 1 fresh match
        assertThat(d.observe(T, 8.0)).isFalse();             // dedup, still 1
        assertThat(d.observe(T, 8.1)).isFalse();             // dedup
        assertThat(d.observe(T.plusSeconds(60), 8.0)).isTrue(); // new ts → 2 → fires
    }

    @Test
    void valueOutsideToleranceResetsConsecutiveCounter() {
        PhaseTransitionDetector d = PhaseTransitionDetector.atTarget(8.0, 0.25, 2);
        d.observe(T, 8.0);                                    // 1
        d.observe(T.plusSeconds(60), 7.0);                    // outside tolerance → reset to 0
        assertThat(d.observe(T.plusSeconds(120), 8.0)).isFalse(); // 1
        assertThat(d.observe(T.plusSeconds(180), 8.0)).isTrue();  // 2 → fires
    }

    @Test
    void atTargetWithSampleCountOneFiresOnFirstFreshMatch() {
        PhaseTransitionDetector d = PhaseTransitionDetector.atTarget(8.0, 0.25, 1);
        assertThat(d.observe(T, 8.0)).isTrue();
    }

    @Test
    void belowTargetFiresWhenValueDropsBelowTargetMinusTolerance() {
        PhaseTransitionDetector d = PhaseTransitionDetector.belowTarget(8.0, 0.5, 2);
        d.observe(T, 8.0);                                    // not below 7.5 → 0
        d.observe(T.plusSeconds(60), 7.6);                    // not below → 0
        assertThat(d.observe(T.plusSeconds(120), 7.4)).isFalse(); // below → 1
        assertThat(d.observe(T.plusSeconds(180), 7.0)).isTrue();  // below → 2 → fires
    }

    @Test
    void hasFiredReportsCumulativeState() {
        PhaseTransitionDetector d = PhaseTransitionDetector.atTarget(8.0, 0.25, 2);
        assertThat(d.hasFired()).isFalse();
        d.observe(T, 8.0);
        assertThat(d.hasFired()).isFalse();
        d.observe(T.plusSeconds(60), 8.0);
        assertThat(d.hasFired()).isTrue();
        // even after a non-matching sample, hasFired stays based on current consecutive
        d.observe(T.plusSeconds(120), 1.0);
        assertThat(d.hasFired()).isFalse();
    }

    @Test
    void freshSampleCountReportsHowManyDistinctTimestampsObserved() {
        PhaseTransitionDetector d = PhaseTransitionDetector.atTarget(8.0, 0.25, 2);
        d.observe(T, 8.0);
        d.observe(T, 8.0);                          // dup
        d.observe(T.plusSeconds(60), 8.0);
        d.observe(T.plusSeconds(120), 7.0);
        assertThat(d.freshSampleCount()).isEqualTo(3);
    }
}
