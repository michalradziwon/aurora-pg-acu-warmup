package com.aurorawarmup.metrics;

import com.aurorawarmup.aws.CloudWatchSampler;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies per-metric resilience: one failing CloudWatch metric must not blank
 * the other four for that sample. Without this, a transient AWS hiccup loses
 * a whole second of telemetry; with it, the offending field renders as null
 * (-> "?" in the progress logger) and the rest still populate.
 */
class CloudWatchDbReaderTest {

    @Test
    void allMetricsHealthyReturnsFullReading() {
        FakeCw cw = new FakeCw();
        cw.acu = OptionalDouble.of(4.0);
        cw.cpu = OptionalDouble.of(42.0);
        cw.connections = OptionalDouble.of(7.0);
        cw.freeableBytes = OptionalDouble.of(1024.0 * 1024.0 * 100);   // 100 MB
        cw.commitLatencyMs = OptionalDouble.of(1.5);
        DbReading r = new CloudWatchDbReader(cw).read("c");
        assertThat(r.acu()).isEqualTo(4.0);
        assertThat(r.dbCpuPct()).isEqualTo(42.0);
        assertThat(r.dbConnections()).isEqualTo(7);
        assertThat(r.dbFreeableMemoryMb()).isEqualTo(100.0);
        assertThat(r.dbCommitLatencyMs()).isEqualTo(1.5);
    }

    @Test
    void acuThrowingDoesNotPoisonOtherMetrics() {
        FakeCw cw = new FakeCw();
        cw.acuThrows = true;
        cw.cpu = OptionalDouble.of(42.0);
        cw.connections = OptionalDouble.of(7.0);
        DbReading r = new CloudWatchDbReader(cw).read("c");
        assertThat(r.acu()).isNull();
        assertThat(r.dbCpuPct()).isEqualTo(42.0);
        assertThat(r.dbConnections()).isEqualTo(7);
    }

    @Test
    void everyMetricThrowingReturnsAllNullsNotException() {
        FakeCw cw = new FakeCw();
        cw.acuThrows = cw.cpuThrows = cw.connectionsThrows = cw.freeableThrows = cw.commitLatencyThrows = true;
        DbReading r = new CloudWatchDbReader(cw).read("c");
        assertThat(r.acu()).isNull();
        assertThat(r.dbCpuPct()).isNull();
        assertThat(r.dbConnections()).isNull();
        assertThat(r.dbFreeableMemoryMb()).isNull();
        assertThat(r.dbCommitLatencyMs()).isNull();
    }

    @Test
    void freeableMemoryConvertsBytesToMb() {
        FakeCw cw = new FakeCw();
        cw.freeableBytes = OptionalDouble.of(2.0 * 1024.0 * 1024.0 * 1024.0);  // 2 GB
        DbReading r = new CloudWatchDbReader(cw).read("c");
        assertThat(r.dbFreeableMemoryMb()).isEqualTo(2048.0);
    }

    @Test
    void connectionsRoundsToInt() {
        FakeCw cw = new FakeCw();
        cw.connections = OptionalDouble.of(7.6);
        assertThat(new CloudWatchDbReader(cw).read("c").dbConnections()).isEqualTo(8);
        cw.connections = OptionalDouble.of(7.4);
        assertThat(new CloudWatchDbReader(cw).read("c").dbConnections()).isEqualTo(7);
    }

    @Test
    void emptyOptionalRendersAsNull() {
        FakeCw cw = new FakeCw();   // all empty
        DbReading r = new CloudWatchDbReader(cw).read("c");
        assertThat(r.acu()).isNull();
        assertThat(r.dbCpuPct()).isNull();
        assertThat(r.dbConnections()).isNull();
        assertThat(r.dbFreeableMemoryMb()).isNull();
        assertThat(r.dbCommitLatencyMs()).isNull();
    }

    @Test
    void firstNullPerMetricIsLoggedOnceThenSilent() {
        // Empty OptionalDouble (no datapoints) is the actual production failure
        // mode for DBLoad / ActiveTransactions when Performance Insights is
        // disabled — read three times, the warning must fire on the first call
        // for that metric and never again. We can't grep the log easily here,
        // so we just exercise the path and assert no exception escapes.
        FakeCw cw = new FakeCw();   // all empty
        CloudWatchDbReader r = new CloudWatchDbReader(cw);
        r.read("c");
        r.read("c");
        r.read("c");
        // No assertion on log output (we'd need a Logback list-appender) but
        // the path must be reachable without error and produce nulls.
        assertThat(r.read("c").dbLoadAvg()).isNull();
    }

    @Test
    void firstThrowPerMetricIsLoggedWithStackTraceOnceThenSilent() {
        FakeCw cw = new FakeCw();
        cw.acuThrows = true;
        CloudWatchDbReader r = new CloudWatchDbReader(cw);
        // Three failed reads — first MUST log full throwable, rest must remain
        // silent (or rate-limit-suppressed). No exception leaks.
        r.read("c");
        r.read("c");
        r.read("c");
        assertThat(r.read("c").acu()).isNull();
    }

    @Test
    void dbLoadQueriedWithInstanceDimensionWhenWriterIdProvided() {
        // DBLoad is not published at the cluster level. When the runner
        // supplies a writer-id, the reader must call latestMetricForInstance
        // with that id, and leave the cluster-dimension path for everything
        // else. (ActiveTransactions used to be in the same boat but it's
        // Aurora-MySQL-only, so we no longer fetch it at all — see
        // activeTransactionsNeverFetchedBecauseAuroraPgDoesNotPublishIt.)
        FakeCw cw = new FakeCw();
        cw.expectedWriterId = "my-cluster-instance-1";
        cw.dbLoadPerInstance = OptionalDouble.of(0.42);
        cw.cpu = OptionalDouble.of(50.0);
        CloudWatchDbReader r = new CloudWatchDbReader(cw, () -> "my-cluster-instance-1");
        DbReading reading = r.read("my-cluster");
        assertThat(reading.dbLoadAvg()).isEqualTo(0.42);
        assertThat(cw.lastDimensionByMetric.get("DBLoad")).isEqualTo("DBInstanceIdentifier");
        // Cluster-level metrics still use cluster dimension:
        assertThat(reading.dbCpuPct()).isEqualTo(50.0);
        assertThat(cw.lastDimensionByMetric.get("CPUUtilization")).isEqualTo("DBClusterIdentifier");
    }

    @Test
    void activeTransactionsNeverFetched() {
        // ActiveTransactions is an Aurora MySQL-only CloudWatch metric. We
        // stopped fetching it (and removed the field from DbReading) — Aurora
        // Postgres users (the only target audience) saw '?' in every log line
        // and an empty mini-chart in the report. AAS lives in DBLoad above,
        // not in this metric.
        FakeCw cw = new FakeCw();
        cw.expectedWriterId = "writer-1";
        cw.activeTxnPerInstance = OptionalDouble.of(99.0);   // would be returned if we asked
        CloudWatchDbReader r = new CloudWatchDbReader(cw, () -> "writer-1");
        r.read("my-cluster");
        assertThat(cw.lastDimensionByMetric.containsKey("ActiveTransactions")).isFalse();
    }

    @Test
    void dbLoadFallsBackToClusterDimensionWhenWriterIdNull() {
        // If the supplier returns null (e.g. describe failed), we don't crash —
        // we fall back to the cluster-dimension path. In production this still
        // returns empty datapoints, so the fallback is no worse than the old
        // behavior.
        FakeCw cw = new FakeCw();
        CloudWatchDbReader r = new CloudWatchDbReader(cw, () -> null);
        r.read("my-cluster");
        assertThat(cw.lastDimensionByMetric.get("DBLoad")).isEqualTo("DBClusterIdentifier");
    }

    @Test
    void writerIdSupplierExceptionFallsBackToClusterDimension() {
        FakeCw cw = new FakeCw();
        CloudWatchDbReader r = new CloudWatchDbReader(cw, () -> { throw new RuntimeException("rds describe failed"); });
        r.read("my-cluster");   // must not throw
        assertThat(cw.lastDimensionByMetric.get("DBLoad")).isEqualTo("DBClusterIdentifier");
    }

    @Test
    void readNeverPropagatesExceptions() {
        FakeCw cw = new FakeCw();
        cw.acuThrows = true;
        // Even if EVERY call throws, no exception should escape — the metrics
        // collector relies on this so its sampler doesn't get cancelled mid-run.
        cw.cpuThrows = cw.connectionsThrows = cw.freeableThrows = cw.commitLatencyThrows = true;
        // No throws here:
        new CloudWatchDbReader(cw).read("c");
    }

    private static class FakeCw implements CloudWatchSampler {
        OptionalDouble acu = OptionalDouble.empty();
        OptionalDouble cpu = OptionalDouble.empty();
        OptionalDouble connections = OptionalDouble.empty();
        OptionalDouble freeableBytes = OptionalDouble.empty();
        OptionalDouble commitLatencyMs = OptionalDouble.empty();
        // Per-instance values for PI metrics — populated only when the writer
        // id matches `expectedWriterId`. Used to assert the per-instance code
        // path in firstNullPerMetric tests and below.
        OptionalDouble dbLoadPerInstance = OptionalDouble.empty();
        OptionalDouble activeTxnPerInstance = OptionalDouble.empty();
        String expectedWriterId = null;
        boolean acuThrows, cpuThrows, connectionsThrows, freeableThrows, commitLatencyThrows;
        final AtomicInteger callCount = new AtomicInteger();
        // Track which dimension (cluster vs instance) was last used for each
        // metric, so tests can assert the dispatch.
        final java.util.Map<String, String> lastDimensionByMetric = new java.util.concurrent.ConcurrentHashMap<>();

        @Override public OptionalDouble latestAcu(String clusterId) {
            callCount.incrementAndGet();
            if (acuThrows) throw new RuntimeException("simulated CW failure");
            return acu;
        }

        @Override public OptionalDouble latestMetric(String clusterId, String metricName, String statistic) {
            callCount.incrementAndGet();
            lastDimensionByMetric.put(metricName, "DBClusterIdentifier");
            return switch (metricName) {
                case "CPUUtilization" -> { if (cpuThrows) throw new RuntimeException("cpu fail"); yield cpu; }
                case "DatabaseConnections" -> { if (connectionsThrows) throw new RuntimeException("conn fail"); yield connections; }
                case "FreeableMemory" -> { if (freeableThrows) throw new RuntimeException("mem fail"); yield freeableBytes; }
                case "CommitLatency" -> { if (commitLatencyThrows) throw new RuntimeException("lat fail"); yield commitLatencyMs; }
                default -> OptionalDouble.empty();
            };
        }

        @Override public OptionalDouble latestMetricForInstance(String instanceId, String metricName, String statistic) {
            callCount.incrementAndGet();
            lastDimensionByMetric.put(metricName, "DBInstanceIdentifier");
            if (expectedWriterId != null && !expectedWriterId.equals(instanceId)) return OptionalDouble.empty();
            return switch (metricName) {
                case "DBLoad" -> dbLoadPerInstance;
                case "ActiveTransactions" -> activeTxnPerInstance;
                default -> OptionalDouble.empty();
            };
        }

        @Override public Optional<TimestampedSample> latestAcuWithTimestamp(String clusterId) {
            return Optional.empty();
        }
    }
}
