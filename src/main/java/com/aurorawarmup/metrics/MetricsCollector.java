package com.aurorawarmup.metrics;

import com.aurorawarmup.session.SessionWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * 1Hz sampler that snapshots cluster + session-pool state into {@code timeseries.csv}
 * for the duration of a run. Lifted from amq-hammer with the broker/CW two-supplier
 * model collapsed into a single CW-backed {@link DbReading}, and AMQ-specific columns
 * replaced with session/query columns.
 *
 * <p>Robust against sampler failures: rate-limited WARN (10 per 30s sliding window)
 * plus a 30s heartbeat ensure visibility even if every sample throws.</p>
 */
public class MetricsCollector implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(MetricsCollector.class);

    private static final int ERROR_BUDGET_PER_WINDOW = 10;
    private static final long ERROR_WINDOW_NANOS = Duration.ofSeconds(30).toNanos();
    private static final long HEARTBEAT_NANOS = Duration.ofSeconds(30).toNanos();

    public static class Sources {
        Supplier<DbReading> db;
        double acuMin;
        double acuMax;
        SessionWorker.Counters counters;
        LatencyHistogram latencies;
        IntSupplier targetSessions = () -> 0;
        IntSupplier activeSessions = () -> 0;
        Supplier<String> clusterStatus = () -> null;

        public static Builder builder() { return new Builder(); }

        public static class Builder {
            private final Sources s = new Sources();
            public Builder dbSampler(Supplier<DbReading> d) { s.db = d; return this; }
            public Builder acuConfig(double min, double max) { s.acuMin = min; s.acuMax = max; return this; }
            public Builder counters(SessionWorker.Counters c) { s.counters = c; return this; }
            public Builder latencies(LatencyHistogram h) { s.latencies = h; return this; }
            public Builder targetSessions(IntSupplier t) { s.targetSessions = t; return this; }
            public Builder activeSessions(IntSupplier a) { s.activeSessions = a; return this; }
            public Builder clusterStatusSupplier(Supplier<String> r) { s.clusterStatus = r; return this; }
            public Sources build() { return s; }
        }
    }

    private final Path csvPath;
    private final Sources src;
    private final Clock clock;
    private final Duration interval;
    private final ProgressLogger progress = new ProgressLogger();
    private final MemoryMXBean memoryBean = ManagementFactory.getMemoryMXBean();
    private final java.lang.management.OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
    private final Method getProcessCpuLoadMethod = resolveGetProcessCpuLoad();

    private CsvRowWriter writer;
    private ScheduledExecutorService exec;
    private Instant startAt;
    private volatile String phase = "idle";
    private final AtomicLong lastCompleted = new AtomicLong();
    private volatile Sample latestSample;

    private final java.util.Deque<Long> recentErrorTimestamps = new java.util.concurrent.ConcurrentLinkedDeque<>();
    private volatile long lastHeartbeatAt = 0;
    private final AtomicLong samplesTaken = new AtomicLong();
    private final AtomicLong samplesFailed = new AtomicLong();

    public MetricsCollector(Path csvPath, Sources src, Clock clock, Duration interval) {
        this.csvPath = csvPath;
        this.src = src;
        this.clock = clock;
        this.interval = interval;
    }

    public Sample getLatestSample() { return latestSample; }

    public synchronized void start(String phase) throws IOException {
        if (writer != null) throw new IllegalStateException("already started");
        writer = new CsvRowWriter(csvPath);
        writer.writeHeader();
        this.phase = phase;
        this.startAt = clock.instant();
        this.exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "metrics-collector"); t.setDaemon(true); return t;
        });
        samplesTaken.set(0);
        samplesFailed.set(0);
        lastHeartbeatAt = System.nanoTime();
        LOG.info("metrics collector started (phase={}, interval={}ms)", phase, interval.toMillis());
        exec.scheduleAtFixedRate(this::sampleSafe, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void setPhase(String phase) { this.phase = phase; }

    public synchronized void stop() throws IOException {
        if (exec != null) {
            exec.shutdownNow();
            // Wait for any in-flight sampler task to finish before we close the
            // writer underneath it. shutdownNow alone returns immediately; if a
            // sampler is partway through writing a CSV row we'd race it. 2s is
            // plenty (each sample is sub-millisecond on the happy path; the
            // slowest path is a CW timeout, which we already cap upstream).
            try { exec.awaitTermination(2, TimeUnit.SECONDS); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
        if (writer != null) { writer.flush(); writer.close(); writer = null; }
        LOG.info("metrics collector stopped (samples={} failures={})",
                samplesTaken.get(), samplesFailed.get());
    }

    @Override public void close() throws IOException { stop(); }

    private void sampleSafe() {
        long now = System.nanoTime();
        try {
            sampleOnce();
            samplesTaken.incrementAndGet();
        } catch (Throwable t) {
            samplesFailed.incrementAndGet();
            if (tryConsumeErrorBudget(now)) {
                LOG.warn("metrics sample failed ({}: {})",
                        t.getClass().getSimpleName(), t.getMessage());
            }
        }
        if (now - lastHeartbeatAt >= HEARTBEAT_NANOS) {
            lastHeartbeatAt = now;
            LOG.info("metrics collector heartbeat: phase={} samples={} failures={}",
                    phase, samplesTaken.get(), samplesFailed.get());
        }
    }

    private boolean tryConsumeErrorBudget(long nowNanos) {
        long cutoff = nowNanos - ERROR_WINDOW_NANOS;
        while (!recentErrorTimestamps.isEmpty() && recentErrorTimestamps.peekFirst() < cutoff) {
            recentErrorTimestamps.pollFirst();
        }
        if (recentErrorTimestamps.size() >= ERROR_BUDGET_PER_WINDOW) return false;
        recentErrorTimestamps.offerLast(nowNanos);
        return true;
    }

    private void sampleOnce() throws IOException {
        DbReading db = src.db == null ? DbReading.empty() : src.db.get();
        Instant now = clock.instant();
        long elapsed = Duration.between(startAt, now).toMillis();

        long completed = src.counters == null ? 0 : src.counters.completed.get();
        long failed = src.counters == null ? 0 : src.counters.failed.get();
        long failoverRecovered = src.counters == null ? 0 : src.counters.failoverRecovered.get();
        long delta = completed - lastCompleted.getAndSet(completed);
        double intervalSec = Math.max(interval.toMillis() / 1000.0, 0.001);
        double throughput = delta / intervalSec;

        LatencyHistogram.Snapshot snap = src.latencies == null
                ? new LatencyHistogram.Snapshot(0, 0, 0, 0)
                : src.latencies.snapshotAndReset();

        long heapUsed = memoryBean.getHeapMemoryUsage().getUsed();
        long heapMax = memoryBean.getHeapMemoryUsage().getMax();
        double runnerHeapPct = heapMax > 0 ? (double) heapUsed / heapMax : 0.0;
        long runnerHeapMb = heapUsed / (1024L * 1024L);
        double runnerCpuPct = 0.0;
        if (getProcessCpuLoadMethod != null) {
            try {
                double load = (double) getProcessCpuLoadMethod.invoke(osBean);
                runnerCpuPct = load >= 0 ? load : 0.0;
            } catch (ReflectiveOperationException ignored) { /* leave at 0 */ }
        }

        String clusterStatus = null;
        try { clusterStatus = src.clusterStatus.get(); }
        catch (Throwable t) { /* reader is itself error-tolerant; just in case */ }

        Sample s = new Sample(now, elapsed, phase,
                db.acu(), src.acuMin, src.acuMax,
                db.dbConnections(), db.dbCpuPct(), db.dbFreeableMemoryMb(), db.dbCommitLatencyMs(),
                src.targetSessions.getAsInt(), src.activeSessions.getAsInt(),
                completed, failed, failoverRecovered,
                throughput,
                snap.p50Micros() / 1000, snap.p95Micros() / 1000, snap.p99Micros() / 1000,
                runnerHeapPct, runnerHeapMb, runnerCpuPct,
                clusterStatus);
        this.latestSample = s;
        synchronized (this) { if (writer != null) writer.writeRow(s); }
        progress.maybeLog(s);
    }

    private static Method resolveGetProcessCpuLoad() {
        try {
            Class<?> sunOsBean = Class.forName("com.sun.management.OperatingSystemMXBean");
            if (sunOsBean.isInstance(ManagementFactory.getOperatingSystemMXBean())) {
                return sunOsBean.getMethod("getProcessCpuLoad");
            }
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {}
        return null;
    }
}
