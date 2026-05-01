package com.aurorawarmup.metrics;

import org.HdrHistogram.ConcurrentHistogram;
import org.HdrHistogram.Histogram;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicLong;

public class LatencyHistogram {

    private static final Logger LOG = LoggerFactory.getLogger(LatencyHistogram.class);

    // 10-minute ceiling. Aurora cold-start queries during ACU scale-up have
    // been observed at ~67 seconds in production, and IAM-token refresh storms
    // can push individual queries multiple minutes when the cluster is under
    // duress. Anything above 10 minutes is clamped (and counted) rather than
    // throwing — a single overflow used to kill the worker thread.
    static final long MAX_MICROS = 600_000_000L;

    private final ConcurrentHistogram live   = new ConcurrentHistogram(1, MAX_MICROS, 3);
    private final ConcurrentHistogram global = new ConcurrentHistogram(1, MAX_MICROS, 3);
    private final AtomicLong overflowCount = new AtomicLong();

    public void recordMicros(long micros) {
        if (micros < 0) return;
        long clamped = micros;
        if (micros > MAX_MICROS) {
            long n = overflowCount.incrementAndGet();
            // Log just the first overflow per process (cheap) so it's visible
            // without flooding when a sustained slow-query window happens.
            if (n == 1) {
                LOG.warn("latency {} micros exceeded histogram ceiling {} micros; clamping (further overflows silent, count in summary)",
                        micros, MAX_MICROS);
            }
            clamped = MAX_MICROS;
        }
        live.recordValue(clamped);
        global.recordValue(clamped);
    }

    public long overflowCount() { return overflowCount.get(); }

    /** Windowed percentile — reflects only data since the last {@link #snapshotAndReset()}. */
    public long percentileMicros(double p) { return live.getValueAtPercentile(p); }

    /** Cumulative percentile — never reset; covers the full run lifetime. */
    public long globalPercentileMicros(double p) { return global.getValueAtPercentile(p); }

    public synchronized Snapshot snapshotAndReset() {
        Histogram copy = live.copy();
        live.reset();
        return new Snapshot(
                copy.getValueAtPercentile(50),
                copy.getValueAtPercentile(95),
                copy.getValueAtPercentile(99),
                copy.getTotalCount());
    }

    public record Snapshot(long p50Micros, long p95Micros, long p99Micros, long count) {}
}
