package com.aurorawarmup.lazy;

import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.metrics.ClusterStatusReader;
import com.aurorawarmup.metrics.CloudWatchDbReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public final class LazyAcuAdjustmentRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LazyAcuAdjustmentRunner.class);

    private final String clusterId;
    private final LazyAcuParams params;
    private final RdsClient rds;
    private final CloudWatchSampler cw;
    private final Path outputDir;

    public LazyAcuAdjustmentRunner(String clusterId, LazyAcuParams params, RdsClient rds,
                                   CloudWatchSampler cw, Path outputDir) {
        this.clusterId = clusterId;
        this.params = params;
        this.rds = rds;
        this.cw = cw;
        this.outputDir = outputDir;
    }

    public int run() throws IOException {
        Path trajectoryPath = outputDir.resolve("lazy-acu-trajectory.csv");
        Path summaryPath = outputDir.resolve("lazy-acu-summary.json");
        Path reportPath = outputDir.resolve("lazy-acu-report.html");

        ClusterStatusReader statusReader = new ClusterStatusReader(rds, clusterId);
        // Resolve writer id once at startup; cache via a memoizing supplier so
        // we don't hammer DescribeDBClusters every poll. Failover during a
        // single run is rare; the metric just goes empty for one run if it
        // happens. Returns null (and CloudWatchDbReader silently falls back to
        // cluster-dimension querying) if the lookup fails.
        String[] cachedWriter = { null };
        boolean[] writerResolved = { false };
        java.util.function.Supplier<String> writerIdSupplier = () -> {
            if (!writerResolved[0]) {
                try { cachedWriter[0] = rds.describeWriterInstanceId(clusterId); }
                catch (Throwable t) { LOG.warn("describeWriterInstanceId failed: {}", t.toString()); }
                writerResolved[0] = true;
                LOG.info("lazy-acu-adjustment: resolved writer instance for PI metrics: {}",
                        cachedWriter[0] == null ? "(none — PI metrics will fall back to cluster dimension and likely return empty)" : cachedWriter[0]);
            }
            return cachedWriter[0];
        };
        CloudWatchDbReader dbReader = new CloudWatchDbReader(cw, writerIdSupplier);

        Instant startedAt = Instant.now();
        LazyAcuOrchestrator orch = new LazyAcuOrchestrator(
                clusterId, params, rds, () -> cw.latestAcu(clusterId),
                Clock.systemUTC(), Duration.ofSeconds(3),
                () -> dbReader.read(clusterId),
                () -> rds.describeCluster(clusterId),
                statusReader::read);
        LazyAcuResult result = orch.run();
        Instant finishedAt = Instant.now();

        // Write per-poll trajectory CSV directly from the rich trajectory rows.
        try (BufferedWriter w = Files.newBufferedWriter(trajectoryPath)) {
            w.write("ts,elapsed_s,phase,band_min,band_max,acu_observed,cluster_status,"
                    + "db_conn,db_cpu_pct,db_freeable_memory_mb,db_load,db_commit_latency_ms");
            w.newLine();
            java.time.Instant t0 = null;
            for (LazyAcuResult.PhaseRow p : result.phases()) {
                for (LazyTrajectoryRow row : p.trajectory()) {
                    if (t0 == null) t0 = row.timestamp();
                    long elapsedS = java.time.Duration.between(t0, row.timestamp()).toSeconds();
                    com.aurorawarmup.metrics.DbReading db = row.db() == null
                            ? com.aurorawarmup.metrics.DbReading.empty() : row.db();
                    w.write(row.timestamp() + "," + elapsedS + "," + p.phase() + ","
                            + row.bandMin() + "," + row.bandMax() + ","
                            + (row.acu() == null ? "" : row.acu()) + ","
                            + (row.clusterStatus() == null ? "" : row.clusterStatus()) + ","
                            + (db.dbConnections() == null ? "" : db.dbConnections()) + ","
                            + (db.dbCpuPct() == null ? "" : db.dbCpuPct()) + ","
                            + (db.dbFreeableMemoryMb() == null ? "" : db.dbFreeableMemoryMb()) + ","
                            + (db.dbLoadAvg() == null ? "" : db.dbLoadAvg()) + ","
                            + (db.dbCommitLatencyMs() == null ? "" : db.dbCommitLatencyMs()));
                    w.newLine();
                }
            }
        }

        new LazySummaryWriter().writeJson(clusterId, result, summaryPath);
        new LazySummaryWriter().printTable(clusterId, result, System.out);

        String label = outputDir.getFileName() == null ? "lazy-run" : outputDir.getFileName().toString();
        new LazyAcuReport().write(outputDir, clusterId, label,
                buildParams(params), buildMeta(startedAt, finishedAt));

        // Exit 0 iff every phase that has a convergence gate converged.
        boolean allConverged = result.phases().stream()
                .filter(p -> p.phase() != LazyPhase.LAZY_SETTLE
                          && p.phase() != LazyPhase.LAZY_RESTORE)
                .allMatch(LazyAcuResult.PhaseRow::converged);
        return allConverged ? 0 : 1;
    }

    static Map<String, Object> buildParams(LazyAcuParams p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("range_min", p.rangeMin());
        m.put("range_max", p.rangeMax());
        m.put("warmed", p.warmed());
        m.put("drop_max", p.dropMax());
        m.put("phase_timeout", humanDuration(p.phaseTimeout()));
        m.put("settle_duration", humanDuration(p.settleDuration()));
        return m;
    }

    static Map<String, Object> buildMeta(Instant startedAt, Instant finishedAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("started_at", startedAt.toString());
        m.put("finished_at", finishedAt.toString());
        String region = System.getenv("AWS_REGION");
        if (region == null) region = System.getenv("AWS_DEFAULT_REGION");
        if (region != null) m.put("region", region);
        try {
            m.put("host", InetAddress.getLocalHost().getHostName());
        } catch (UnknownHostException ignored) { /* leave host out */ }
        String image = System.getenv("IMAGE_TAG");
        if (image != null) m.put("image_tag", image);
        // pi_enabled is inferred by LazyAcuReport from the trajectory itself.
        return m;
    }

    /** Render a {@link Duration} like "10m" / "60s" / "1h 30m" / "PT5M3S" → "5m 03s". */
    static String humanDuration(Duration d) {
        if (d == null) return "—";
        long total = d.getSeconds();
        if (total <= 0) return "0s";
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        StringBuilder sb = new StringBuilder();
        if (h > 0) sb.append(h).append("h");
        if (m > 0) { if (sb.length() > 0) sb.append(' '); sb.append(m).append("m"); }
        if (s > 0 || sb.length() == 0) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s).append("s");
        }
        return sb.toString();
    }
}
