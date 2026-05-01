package com.aurorawarmup.metrics;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LatencyHistogramTest {

    @Test
    void percentilesAfterRecording() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 1000; i++) h.recordMicros(i);
        assertThat(h.percentileMicros(50)).isCloseTo(500, org.assertj.core.data.Offset.offset(50L));
        assertThat(h.percentileMicros(95)).isCloseTo(950, org.assertj.core.data.Offset.offset(50L));
        assertThat(h.percentileMicros(99)).isCloseTo(990, org.assertj.core.data.Offset.offset(50L));
    }

    @Test
    void snapshotResetsWindow() {
        LatencyHistogram h = new LatencyHistogram();
        h.recordMicros(100); h.recordMicros(200);
        LatencyHistogram.Snapshot s = h.snapshotAndReset();
        assertThat(s.p50Micros()).isBetween(100L, 200L);
        assertThat(h.percentileMicros(50)).isEqualTo(0);
    }

    @Test
    void globalPercentileSurvivesSnapshotReset() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 1000; i++) h.recordMicros(i);
        h.snapshotAndReset();
        assertThat(h.percentileMicros(50)).isEqualTo(0);
        assertThat(h.globalPercentileMicros(50)).isCloseTo(500, org.assertj.core.data.Offset.offset(50L));
    }

    @Test
    void recordMicrosDoesNotThrowOnVeryLargeValue() {
        // The previous 60s ceiling killed worker threads with
        // ArrayIndexOutOfBoundsException when an Aurora cold-start query took
        // ~67 seconds. Production observation: query latencies up to several
        // minutes are realistic during ACU scale-up. The histogram must clamp
        // overflows silently (or raise the ceiling enough that overflow is
        // genuinely unexpected) — never throw.
        LatencyHistogram h = new LatencyHistogram();
        // 67-second query (the value from the production stack trace)
        h.recordMicros(67_236_412L);
        // 5-minute query — outside the new 10-minute ceiling, must still not throw
        h.recordMicros(300_000_000L);
        // Wildly out of range
        h.recordMicros(60L * 60L * 1_000_000L);   // 1 hour
    }

    @Test
    void recordMicrosClampsOverflowToCeiling() {
        // After clamping, percentiles still report sensible values rather than 0.
        LatencyHistogram h = new LatencyHistogram();
        h.recordMicros(60L * 60L * 1_000_000L);   // 1 hour, clamped to ceiling
        // Clamped value should be the histogram's max (10 minutes = 600M micros)
        assertThat(h.percentileMicros(50)).isGreaterThanOrEqualTo(599_000_000L);
    }
}
