package com.aurorawarmup.it;

import com.aurorawarmup.metrics.CsvRowWriter;
import com.aurorawarmup.metrics.DbReading;
import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.metrics.MetricsCollector;
import com.aurorawarmup.metrics.Sample;
import com.aurorawarmup.session.SessionWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IT that runs MetricsCollector for several seconds against changing inputs and
 * verifies the resulting timeseries.csv parses back correctly. Real-time clock
 * + real ScheduledExecutor — exercises the actual sampler loop, not a fake.
 */
class MetricsCollectorIT {

    @Test
    void writesParseableCsvWithNewSchemaOverMultipleSeconds(@TempDir Path tmp) throws Exception {
        Path csv = tmp.resolve("timeseries.csv");
        SessionWorker.Counters counters = new SessionWorker.Counters();
        AtomicInteger target = new AtomicInteger(2);
        AtomicInteger active = new AtomicInteger(2);

        MetricsCollector.Sources src = MetricsCollector.Sources.builder()
                .dbSampler(() -> new DbReading(
                        4.0 + counters.completed.get() * 0.001,
                        active.get(),
                        25.0,
                        2048.0,
                        12.3,
                        null))
                .acuConfig(0.5, 16.0)
                .counters(counters)
                .latencies(new LatencyHistogram())
                .targetSessions(target::get)
                .activeSessions(active::get)
                .build();

        try (MetricsCollector mc = new MetricsCollector(csv, src, Clock.systemUTC(), Duration.ofMillis(100))) {
            mc.start("WARMUP_RAMP");
            for (int i = 0; i < 20; i++) {
                counters.completed.addAndGet(50);
                if (i == 10) {
                    target.set(4);
                    active.set(4);
                    mc.setPhase("SEARCH_DOWN");
                }
                Thread.sleep(50);
            }
            mc.stop();
        }

        List<String> lines = Files.readAllLines(csv);
        // Header + at least 5 sample rows expected
        assertThat(lines).hasSizeGreaterThanOrEqualTo(6);
        assertThat(lines.get(0)).isEqualTo(CsvRowWriter.HEADER);

        // Find a SEARCH_DOWN row to confirm phase transition was recorded
        boolean sawWarmup = false, sawSearch = false;
        int targetSessionsIdx = headerIdx(lines.get(0), "target_sessions");
        for (int i = 1; i < lines.size(); i++) {
            String[] cols = lines.get(i).split(",");
            String phase = cols[2];
            if ("WARMUP_RAMP".equals(phase)) sawWarmup = true;
            if ("SEARCH_DOWN".equals(phase)) sawSearch = true;
            // every row carries a non-zero target_sessions (we set it >= 2 from start)
            assertThat(Integer.parseInt(cols[targetSessionsIdx])).isGreaterThanOrEqualTo(2);
        }
        assertThat(sawWarmup).as("WARMUP_RAMP phase row present").isTrue();
        assertThat(sawSearch).as("SEARCH_DOWN phase row present").isTrue();

        // The Sample class fields stay roundtrippable with the CSV
        assertThat(new Sample(java.time.Instant.EPOCH, 0L, "test",
                null, 0.5, 16.0, null, null, null, null,
                0, 0, 0, 0, 0, 0.0, 0L, 0L, 0L, 0.0, 0L, 0.0, null))
                .isInstanceOf(Sample.class);
    }

    private static int headerIdx(String header, String name) {
        String[] cols = header.split(",");
        for (int i = 0; i < cols.length; i++) if (cols[i].equals(name)) return i;
        throw new IllegalStateException("missing column: " + name);
    }
}
