package com.aurorawarmup.metrics;

import com.aurorawarmup.aws.CloudWatchSampler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Supplier;

/**
 * Reads the five CloudWatch metrics that populate {@link DbReading} with
 * <strong>per-metric</strong> exception tolerance: a transient AWS hiccup on
 * one metric must not blank the other four for that sample. Failed metrics
 * render as {@code null} (-> {@code "?"} in {@link ProgressLogger}). All
 * exceptions are swallowed; failures are logged at {@code WARN} via a
 * rate-limited budget (10 per 30s sliding window) so a sustained outage is
 * visible without flooding the log.
 *
 * <p>This is the supplier wired into {@link MetricsCollector.Sources#dbSampler}.
 * The collector's outer try/catch already protects the whole sample loop, but
 * upstream failure-tolerance here means the sample is still written (with
 * partial CW data) and the {@link ProgressLogger} line still fires every 5s,
 * instead of going silent for the whole bad-CW window.</p>
 */
public final class CloudWatchDbReader {

    private static final Logger LOG = LoggerFactory.getLogger(CloudWatchDbReader.class);
    private static final int ERROR_BUDGET_PER_WINDOW = 10;
    private static final long ERROR_WINDOW_NANOS = Duration.ofSeconds(30).toNanos();

    private final CloudWatchSampler cw;
    private final java.util.function.Supplier<String> writerInstanceIdSupplier;
    private final ConcurrentLinkedDeque<Long> recentErrorTimestamps = new ConcurrentLinkedDeque<>();
    private final Set<String> firstFailureLogged = ConcurrentHashMap.newKeySet();

    public CloudWatchDbReader(CloudWatchSampler cw) {
        this(cw, null);
    }

    /**
     * @param writerInstanceIdSupplier nullable; if provided and returns a non-null
     *        instance id, Performance-Insights metrics ({@code DBLoad},
     *        {@code ActiveTransactions}) are queried with the
     *        {@code DBInstanceIdentifier} dimension. Required because PI metrics
     *        are not published at the cluster level — querying them with
     *        {@code DBClusterIdentifier} returns zero datapoints even when PI
     *        is enabled. If the supplier is null or returns null, falls back
     *        to cluster-dimension querying (the pre-fix behavior).
     */
    public CloudWatchDbReader(CloudWatchSampler cw, java.util.function.Supplier<String> writerInstanceIdSupplier) {
        this.cw = cw;
        this.writerInstanceIdSupplier = writerInstanceIdSupplier;
    }

    public DbReading read(String clusterId) {
        Double acu = tryGet("ServerlessDatabaseCapacity", () -> opt(cw.latestAcu(clusterId)));
        Double cpu = tryGet("CPUUtilization", () -> opt(cw.latestMetric(clusterId, "CPUUtilization", "Average")));
        Integer conns = toInt(tryGet("DatabaseConnections",
                () -> opt(cw.latestMetric(clusterId, "DatabaseConnections", "Average"))));
        Double freeMb = bytesToMb(tryGet("FreeableMemory",
                () -> opt(cw.latestMetric(clusterId, "FreeableMemory", "Average"))));
        Double commitMs = tryGet("CommitLatency",
                () -> opt(cw.latestMetric(clusterId, "CommitLatency", "Average")));
        // PI metrics: prefer per-instance dimension when we know the writer.
        String writerId = resolveWriterId();
        Double dbLoad = tryGet("DBLoad", () -> opt(piMetric(writerId, clusterId, "DBLoad")));
        // ActiveTransactions was removed — it's an Aurora MySQL-only CloudWatch
        // metric that this tool's PG-only target never gets. PI's primary AAS
        // signal lives in DBLoad above (DBLoad IS Average Active Sessions).
        return new DbReading(acu, conns, cpu, freeMb, commitMs, dbLoad);
    }

    private String resolveWriterId() {
        if (writerInstanceIdSupplier == null) return null;
        try { return writerInstanceIdSupplier.get(); }
        catch (Throwable t) { return null; }
    }

    private OptionalDouble piMetric(String writerId, String clusterId, String metricName) {
        if (writerId != null && !writerId.isEmpty()) {
            return cw.latestMetricForInstance(writerId, metricName, "Average");
        }
        // Fall back to cluster-dimension query (pre-fix behavior). Will return
        // empty datapoints in practice, which is exactly what the operator
        // saw before this fix — we don't make it worse.
        return cw.latestMetric(clusterId, metricName, "Average");
    }

    private Double tryGet(String name, Supplier<Double> supplier) {
        try {
            Double v = supplier.get();
            if (v == null && firstFailureLogged.add(name)) {
                LOG.warn("CloudWatch metric '{}' returned no datapoints (first occurrence; will not log this again for this metric); "
                        + "rendering as null. Common causes: Performance Insights not enabled (DBLoad, ActiveTransactions), "
                        + "metric not yet published in the lookback window, or wrong dimension. Subsequent empty results are silent.",
                        name);
            }
            return v;
        } catch (Throwable t) {
            if (firstFailureLogged.add(name)) {
                LOG.warn("CloudWatch metric '{}' read failed (first occurrence; will not log full stack again for this metric); rendering as null",
                        name, t);
            } else if (tryConsumeErrorBudget(System.nanoTime())) {
                LOG.warn("CloudWatch metric '{}' read failed ({}: {}); rendering as null",
                        name, t.getClass().getSimpleName(), t.getMessage());
            }
            return null;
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

    private static Double opt(OptionalDouble o) { return o.isPresent() ? o.getAsDouble() : null; }
    private static Integer toInt(Double d) { return d == null ? null : (int) Math.round(d); }
    private static Double bytesToMb(Double bytes) { return bytes == null ? null : bytes / (1024.0 * 1024.0); }
}
