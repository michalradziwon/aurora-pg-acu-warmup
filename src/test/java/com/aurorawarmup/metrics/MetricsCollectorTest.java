package com.aurorawarmup.metrics;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aurorawarmup.session.SessionWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class MetricsCollectorTest {

    @Test
    void writesNRowsOverTimeWithNewSchema(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        SessionWorker.Counters counters = new SessionWorker.Counters();
        AtomicInteger target = new AtomicInteger(2);
        AtomicInteger active = new AtomicInteger(2);

        MetricsCollector.Sources src = MetricsCollector.Sources.builder()
                .dbSampler(() -> new DbReading(3.5, 5, 25.0, 1024.0, 8.0, null))
                .acuConfig(1.0, 16.0)
                .counters(counters)
                .latencies(new LatencyHistogram())
                .targetSessions(target::get)
                .activeSessions(active::get)
                .build();

        MetricsCollector c = new MetricsCollector(csv, src,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), Duration.ofMillis(10));
        c.start("WARMUP_RAMP");
        for (int i = 0; i < 4; i++) { counters.completed.addAndGet(50); Thread.sleep(20); }
        c.stop();

        String content = Files.readString(csv);
        assertThat(content.split("\n")[0]).isEqualTo(CsvRowWriter.HEADER);
        long bodyLines = content.lines().skip(1).count();
        assertThat(bodyLines).isGreaterThanOrEqualTo(2);
        assertThat(content).contains("WARMUP_RAMP");
        assertThat(content).contains("3.5"); // acu_current
    }

    @Test
    void sampleSafeRateLimitsWarningsAndKeepsScheduling(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        AtomicInteger calls = new AtomicInteger();

        MetricsCollector.Sources src = MetricsCollector.Sources.builder()
                .dbSampler(() -> { calls.incrementAndGet(); throw new RuntimeException("boom"); })
                .acuConfig(1.0, 8.0)
                .counters(new SessionWorker.Counters())
                .latencies(new LatencyHistogram())
                .build();

        ListAppender<ILoggingEvent> cap = new ListAppender<>();
        cap.start();
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        root.addAppender(cap);
        try (MetricsCollector c = new MetricsCollector(csv, src,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), Duration.ofMillis(10))) {
            c.start("test");
            Thread.sleep(120);
            c.stop();
        } finally {
            root.detachAppender(cap);
            cap.stop();
        }

        assertThat(calls.get()).as("scheduler kept firing through repeated throws").isGreaterThan(3);
        long warns = cap.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.contains("metrics sample failed"))
                .count();
        assertThat(warns).as("rate-limited WARNs (1..10 per 30s window)").isBetween(1L, 10L);
    }

    @Test
    void latestSampleAvailableAfterFirstTick(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        SessionWorker.Counters counters = new SessionWorker.Counters();
        MetricsCollector.Sources src = MetricsCollector.Sources.builder()
                .dbSampler(() -> new DbReading(2.0, 1, 10.0, 4096.0, 2.0, null))
                .acuConfig(1.0, 4.0)
                .counters(counters)
                .latencies(new LatencyHistogram())
                .build();
        try (MetricsCollector c = new MetricsCollector(csv, src,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), Duration.ofMillis(10))) {
            c.start("test");
            Thread.sleep(60);
            Sample latest = c.getLatestSample();
            assertThat(latest).isNotNull();
            assertThat(latest.acuCurrent()).isEqualTo(2.0);
            assertThat(latest.dbConnections()).isEqualTo(1);
            assertThat(latest.phase()).isEqualTo("test");
        }
    }

    @Test
    void emittedSampleIncludesClusterStatusFromReader() throws Exception {
        // Build a no-op DB sampler + a status reader stub returning "modifying".
        Path tmp = Files.createTempFile("mc-test", ".csv");
        java.util.function.Supplier<String> statusSupplier = () -> "modifying";

        MetricsCollector.Sources src = MetricsCollector.Sources.builder()
                .dbSampler(DbReading::empty)
                .acuConfig(1.0, 8.0)
                .clusterStatusSupplier(statusSupplier)
                .build();
        MetricsCollector mc = new MetricsCollector(tmp, src, Clock.systemUTC(), Duration.ofMillis(50));

        mc.start("LAZY_FLOOR");
        Thread.sleep(120);
        mc.stop();

        Sample latest = mc.getLatestSample();
        assertThat(latest).isNotNull();
        assertThat(latest.clusterStatus()).isEqualTo("modifying");
    }
}
