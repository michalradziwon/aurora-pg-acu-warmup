package com.aurorawarmup.cli;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.CloudWatchSamplerImpl;
import com.aurorawarmup.aws.RdsClientImpl;
import com.aurorawarmup.config.RunConfig;
import com.aurorawarmup.metrics.CloudWatchDbReader;
import com.aurorawarmup.metrics.ClusterStatusReader;
import com.aurorawarmup.metrics.LatencyHistogram;
import com.aurorawarmup.metrics.MetricsCollector;
import com.aurorawarmup.metrics.MetricsEndpoint;
import com.aurorawarmup.prep.AcuPreparer;
import com.aurorawarmup.prep.BandSidecar;
import com.aurorawarmup.prep.FailoverMonitor;
import com.aurorawarmup.report.SingleRunReport;
import com.aurorawarmup.session.ConnectionFactory;
import com.aurorawarmup.session.SessionPool;
import com.aurorawarmup.session.SessionWorker;
import com.aurorawarmup.session.WrapperPluginConfig;
import com.aurorawarmup.sql.ReadOnlyTxnWrapper;
import com.aurorawarmup.sql.SqlSource;
import com.aurorawarmup.startup.PreflightChecks;
import com.aurorawarmup.warmup.Phase;
import com.aurorawarmup.warmup.StepRow;
import com.aurorawarmup.warmup.WarmupOrchestrator;
import com.aurorawarmup.warmup.WarmupParams;
import com.aurorawarmup.warmup.WarmupResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Command(
    name = "run",
    mixinStandardHelpOptions = true,
    description = "Run a single warmup characterization against an Aurora Postgres cluster."
)
public class RunCommand implements Callable<Integer> {

    private static final Logger LOG = LoggerFactory.getLogger(RunCommand.class);
    private static final DateTimeFormatter DIR_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    // --- Connection ---
    @Option(names = "--jdbc-url", required = true,
            description = "JDBC URL (e.g. jdbc:aws-wrapper:postgresql://host:5432/db)")
    String jdbcUrl;
    @Option(names = "--jdbc-user", required = true) String jdbcUser;
    @Option(names = "--jdbc-pass", defaultValue = "") String jdbcPass;
    @Option(names = "--wrapper-plugins",
            description = "AWS JDBC Wrapper plugins (csv). Default: failover2,efm2 for Aurora; pass empty for vanilla PG.")
    String wrapperPlugins;
    @Option(names = "--wrapper-prop", arity = "0..*", split = ",",
            description = "AWS JDBC Wrapper connection property (key=value, repeatable)")
    Map<String, String> wrapperProps = new LinkedHashMap<>();
    @Option(names = "--unsafe-jdbc-driver", defaultValue = "false") boolean unsafeJdbcDriver;
    @Option(names = "--skip-jdbc-url-rewrite", defaultValue = "false",
            description = "Suppress the WARN logged when a plain jdbc:postgresql:// URL is rewritten")
    boolean skipJdbcUrlRewrite;
    @Option(names = "--iam-region",
            description = "Enable IAM auth via the wrapper's iam plugin and set iamRegion. Implies adding 'iam' to --wrapper-plugins.")
    String iamRegion;
    @Option(names = "--iam-host",
            description = "Optional override for the wrapper's iamHost property. Defaults to the JDBC URL host.")
    String iamHost;

    // --- Cluster ---
    @Option(names = "--rds-cluster-id", required = true) String clusterId;
    @Option(names = "--aws-region", defaultValue = "us-west-2") String awsRegion;
    @Option(names = "--acu-min", defaultValue = "0.5") double acuMin;
    @Option(names = "--acu-max", defaultValue = "32") double acuMax;

    // --- Query ---
    @Option(names = "--sql-file", description = "Path to a single-statement SQL file") Path sqlFile;
    @Option(names = "--sql-inline", description = "Inline SQL (alternative to --sql-file)") String sqlInline;
    @Option(names = "--unsafe-write", defaultValue = "false",
            description = "Skip the BEGIN READ ONLY / ROLLBACK wrap. Logs WARN.") boolean unsafeWrite;

    // --- Warmup tuning ---
    @Option(names = "--warmup-initial-sessions", defaultValue = "1") int warmupInitialSessions;
    @Option(names = "--warmup-multiplier", defaultValue = "2",
            description = "Per-step session multiplier; double allowed (e.g. 1.5). Must be > 1.0.")
    double warmupMultiplier;
    @Option(names = "--warmup-max-sessions", defaultValue = "256") int warmupMaxSessions;
    @Option(names = "--warmup-step-duration", defaultValue = "30s", converter = CliDurationConverter.class)
    Duration warmupStepDuration;
    @Option(names = "--warmup-cw-poll-interval", defaultValue = "5s", converter = CliDurationConverter.class)
    Duration intraStepCwPoll;
    @Option(names = "--max-converge-tolerance", defaultValue = "0.25") double maxConvergeTolerance;
    @Option(names = "--max-converge-samples", defaultValue = "2") int maxConvergeSamples;
    @Option(names = "--drop-tolerance", defaultValue = "0.5") double dropTolerance;
    @Option(names = "--drop-samples", defaultValue = "2") int dropSamples;
    @Option(names = "--prep-timeout", defaultValue = "5m", converter = CliDurationConverter.class)
    Duration prepTimeout;
    @Option(names = "--cooldown-timeout", defaultValue = "5m", converter = CliDurationConverter.class)
    Duration cooldownTimeout;
    @Option(names = "--drop-buffer", defaultValue = "30s", converter = CliDurationConverter.class)
    Duration dropBuffer;

    // --- Operational ---
    @Option(names = "--output-dir", defaultValue = "./results") Path outputDir;
    @Option(names = "--run-label") String runLabel;
    @Option(names = "--metrics-port", defaultValue = "0",
            description = "Expose Prometheus metrics on this port (0 = disabled)") int metricsPort;
    @Option(names = "--restore-band-on-startup", defaultValue = "false",
            description = "On startup, if a .band sidecar from a prior crashed run is present in --output-dir, " +
                          "restore that band before this run touches the cluster.")
    boolean restoreBandOnStartup;

    // --- Test injection seam ---
    private com.aurorawarmup.aws.RdsClient injectedRds;
    private CloudWatchSampler injectedCw;
    public void setClients(com.aurorawarmup.aws.RdsClient rds, CloudWatchSampler cw) {
        this.injectedRds = rds; this.injectedCw = cw;
    }

    @Override
    public Integer call() throws Exception {
        WarmupParams warmup = new WarmupParams(
                warmupInitialSessions, warmupMultiplier, warmupMaxSessions,
                warmupStepDuration, prepTimeout, cooldownTimeout, dropBuffer, intraStepCwPoll,
                maxConvergeTolerance, maxConvergeSamples, dropTolerance, dropSamples);
        RunConfig cfg = RunConfig.builder()
                .jdbcUrl(jdbcUrl).jdbcUser(jdbcUser).jdbcPass(jdbcPass)
                .wrapperPluginsCsv(wrapperPlugins).wrapperProps(wrapperProps).unsafeJdbcDriver(unsafeJdbcDriver)
                .clusterId(clusterId).awsRegion(awsRegion).acuMin(acuMin).acuMax(acuMax)
                .sqlFile(sqlFile).sqlInline(sqlInline).unsafeWrite(unsafeWrite)
                .warmupParams(warmup)
                .outputDir(outputDir).runLabel(runLabel)
                .metricsPort(metricsPort)
                .build();

        if (unsafeWrite) {
            LOG.warn("--unsafe-write is set: queries will NOT be wrapped in BEGIN READ ONLY / ROLLBACK. "
                    + "The supplied SQL will mutate the database if it contains DML/DDL.");
        }

        SqlSource sqlSource = cfg.resolveSql();
        WrapperPluginConfig pluginConfig = wrapperPlugins == null
                ? WrapperPluginConfig.auroraDefaults()
                : WrapperPluginConfig.fromCsv(wrapperPlugins);
        for (Map.Entry<String, String> e : wrapperProps.entrySet()) {
            pluginConfig = pluginConfig.withProp(e.getKey(), e.getValue());
        }
        if (iamRegion != null && !iamRegion.isBlank()) {
            pluginConfig = pluginConfig.withIam(iamRegion, iamHost);
            LOG.info("IAM auth enabled (region={}, host={})", iamRegion, iamHost == null ? "<from URL>" : iamHost);
        }

        // Hold references to the underlying SDK clients so we can close them
        // in the finally block. Both RdsClient and CloudWatchClient implement
        // SdkAutoCloseable; without explicit close they leak the per-client
        // connection pool + credential-provider thread pool until JVM exit —
        // a real leak when SweepCommand runs N RunCommands in one JVM.
        software.amazon.awssdk.services.rds.RdsClient rdsSdk = null;
        CloudWatchClient cwSdk = null;
        com.aurorawarmup.aws.RdsClient rds;
        CloudWatchSampler cw;
        if (injectedRds != null) {
            rds = injectedRds;
        } else {
            rdsSdk = software.amazon.awssdk.services.rds.RdsClient.builder()
                    .region(Region.of(awsRegion)).build();
            rds = new RdsClientImpl(rdsSdk);
        }
        if (injectedCw != null) {
            cw = injectedCw;
        } else {
            cwSdk = CloudWatchClient.builder().region(Region.of(awsRegion)).build();
            cw = new CloudWatchSamplerImpl(cwSdk);
        }
        AcuPreparer prep = new AcuPreparer(rds, cw, Duration.ofSeconds(15), Clock.systemUTC());

        ConnectionFactory connFactory = new ConnectionFactory(jdbcUrl, jdbcUser, jdbcPass,
                pluginConfig, new com.aurorawarmup.session.JdbcConnector.DefaultJdbcConnector(),
                skipJdbcUrlRewrite);

        new PreflightChecks(connFactory, rds, cw).run(clusterId);

        Path bandSidecar = outputDir.resolve(".band");
        if (restoreBandOnStartup) {
            BandSidecar.read(bandSidecar).ifPresent(stored -> {
                if (stored.clusterId().equals(clusterId)) {
                    LOG.warn("found .band sidecar from a prior crashed run; restoring band [{} .. {}] on cluster {}",
                            stored.band().min(), stored.band().max(), clusterId);
                    prep.restoreBand(clusterId, stored.band());
                    BandSidecar.delete(bandSidecar);
                } else {
                    LOG.warn(".band sidecar references cluster '{}' but this run targets '{}'; ignoring",
                            stored.clusterId(), clusterId);
                }
            });
        }

        AcuConfig original = prep.applyConfiguredBand(clusterId, acuMin, acuMax);
        AtomicBoolean bandRestored = new AtomicBoolean(false);
        try { BandSidecar.write(bandSidecar, clusterId, original); }
        catch (Exception e) { LOG.warn("failed to write .band sidecar: {}", e.getMessage()); }

        Path runDir = outputDir.resolve("run-" + DIR_TS.format(Instant.now()));
        Files.createDirectories(runDir);
        Path csvPath = runDir.resolve("timeseries.csv");
        Path summaryPath = runDir.resolve("summary.json");

        ReadOnlyTxnWrapper txn = new ReadOnlyTxnWrapper(unsafeWrite);
        LatencyHistogram latency = new LatencyHistogram();
        SessionWorker.Counters counters = new SessionWorker.Counters();
        // Workers borrow connections from a single shared HikariCP pool sized to
        // the orchestrator's current target. v0.2.9: replaces the prior
        // 1-Connection-per-worker model so DB-side connection count strictly
        // tracks active session count.
        com.aurorawarmup.session.JdbcPool jdbcPool = com.aurorawarmup.session.JdbcPool.builder()
                .jdbcUrl(jdbcUrl).user(jdbcUser).password(jdbcPass)
                .plugins(pluginConfig)
                .skipJdbcUrlRewrite(skipJdbcUrlRewrite)
                .initialSize(Math.max(1, warmupInitialSessions))
                .build();
        SessionPool pool = new SessionPool(jdbcPool.dataSource(), jdbcPool::resize,
                sqlSource.sql(), txn, latency, counters);

        AtomicInteger currentTarget = new AtomicInteger(0);
        CloudWatchDbReader dbReader = new CloudWatchDbReader(cw);
        ClusterStatusReader statusReader = new ClusterStatusReader(rds, clusterId);
        MetricsCollector.Sources mcSources = MetricsCollector.Sources.builder()
                .dbSampler(() -> dbReader.read(clusterId))
                .acuConfig(acuMin, acuMax)
                .counters(counters)
                .latencies(latency)
                .targetSessions(currentTarget::get)
                .activeSessions(pool::activeCount)
                .clusterStatusSupplier(statusReader::read)
                .build();
        MetricsCollector metrics = new MetricsCollector(csvPath, mcSources, Clock.systemUTC(),
                Duration.ofSeconds(1));

        // FailoverMonitor runs in observation-only mode: it records detection in
        // summary.json (`failover_detected`) but does not abort the run. The
        // previous --abort-on-failover flag was a no-op (the orchestrator never
        // checked the flag), so it was removed in v0.2.4.
        FailoverMonitor failover = new FailoverMonitor(rds, clusterId, null);
        failover.start();

        MetricsEndpoint endpoint = null;
        if (metricsPort > 0) {
            endpoint = new MetricsEndpoint(metrics);
            endpoint.start(metricsPort);
        }

        Thread shutdownHook = new Thread(() -> {
            LOG.info("shutdown hook: stopping pool, restoring band");
            try { pool.setTargetSize(0); }
            catch (Exception e) { LOG.debug("shutdown hook: pool.setTargetSize(0) failed", e); }
            try { metrics.stop(); }
            catch (Exception e) { LOG.debug("shutdown hook: metrics.stop failed", e); }
            try {
                // Use the small-budget fast path here. Docker's default
                // --stop-timeout=10 will SIGKILL the JVM if any of these calls
                // hangs for too long; standard restoreBand can sleep 5+ minutes.
                if (bandRestored.compareAndSet(false, true)) prep.restoreBandFast(clusterId, original);
            } catch (Exception e) { LOG.debug("shutdown hook: restoreBandFast failed", e); }
            BandSidecar.delete(bandSidecar);
            try { failover.stop(); }
            catch (Exception e) { LOG.debug("shutdown hook: failover.stop failed", e); }
        }, "aurora-pg-warmup-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        Instant startedAt = Instant.now();
        WarmupResult result;
        List<StepRow> steps = new ArrayList<>();
        boolean abnormalExit = false;
        try {
            metrics.start("PREP_PRE_COOLDOWN");
            WarmupOrchestrator orch = new WarmupOrchestrator(
                    clusterId, acuMin, acuMax, warmup,
                    target -> { currentTarget.set(target); pool.setTargetSize(target); },
                    pool::activeCount,
                    () -> cw.latestAcuWithTimestamp(clusterId),
                    prep, Clock.systemUTC(), WarmupOrchestrator.Sleeper.REAL,
                    steps::add,
                    p -> metrics.setPhase(p.name()));
            result = orch.run();
        } catch (Exception e) {
            abnormalExit = true;
            throw e;
        } finally {
            try { pool.close(); } catch (Exception e) { LOG.debug("pool.close failed", e); }
            try { jdbcPool.close(); } catch (Exception e) { LOG.debug("jdbcPool.close failed", e); }
            try { metrics.stop(); } catch (Exception e) { LOG.debug("metrics.stop failed", e); }
            if (endpoint != null) try { endpoint.stop(); } catch (Exception e) { LOG.debug("endpoint.stop failed", e); }
            try { failover.stop(); } catch (Exception e) { LOG.debug("failover.stop failed", e); }
            if (bandRestored.compareAndSet(false, true)) {
                try { prep.restoreBand(clusterId, original); } catch (Exception e) { LOG.warn("restoreBand failed: {}", e.getMessage()); }
            }
            BandSidecar.delete(bandSidecar);
            try { Runtime.getRuntime().removeShutdownHook(shutdownHook); } catch (IllegalStateException ignored) {}
            // Close the SDK clients we constructed. Skip when injected — the
            // injecting test owns the lifecycle.
            if (rdsSdk != null) try { rdsSdk.close(); } catch (Exception e) { LOG.debug("rds SDK close failed", e); }
            if (cwSdk != null) try { cwSdk.close(); } catch (Exception e) { LOG.debug("cw SDK close failed", e); }
        }

        Instant finishedAt = Instant.now();
        writeSummary(summaryPath, cfg, sqlSource, result, counters, startedAt, finishedAt,
                failover.isFailoverDetected(), abnormalExit, pool.orphanedCount(),
                latency.overflowCount());

        try {
            String label = runLabel != null && !runLabel.isBlank()
                    ? runLabel : runDir.getFileName().toString();
            Path reportPath = new SingleRunReport().write(runDir, label);
            LOG.info("run report: {}", reportPath);
        } catch (Exception e) {
            LOG.warn("failed to render report.html: {}", e.getMessage());
        }

        LOG.info("run complete; results in {}", runDir);
        if (!result.warmupConverged() && result.warmupCapped()) return 4;
        return 0;
    }

    private void writeSummary(Path path, RunConfig cfg, SqlSource sql, WarmupResult result,
                              SessionWorker.Counters counters, Instant startedAt, Instant finishedAt,
                              boolean failoverDetected, boolean abnormalExit,
                              int orphanedWorkers, long latencyOverflowCount) throws Exception {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("run_label", cfg.runLabel());
        json.put("started_at", startedAt.toString());
        json.put("finished_at", finishedAt.toString());
        json.put("cluster_id", cfg.clusterId());
        json.put("aws_region", cfg.awsRegion());
        json.put("acu_min", cfg.acuMin());
        json.put("acu_max", cfg.acuMax());
        json.put("sql", sql.sql());
        json.put("unsafe_write", cfg.unsafeWrite());
        json.put("wrapper_plugins", cfg.wrapperPluginsCsv());
        json.put("warmup_converged", result.warmupConverged());
        json.put("warmup_duration_ms", result.warmupDuration() == null ? null : result.warmupDuration().toMillis());
        json.put("warmup_peak_sessions", result.warmupPeakSessions());
        json.put("warmup_capped", result.warmupCapped());
        json.put("search_down_executed", result.searchDownExecuted());
        json.put("min_sustain_sessions", result.minSustainSessions());
        json.put("cloudwatch_lag_warning", result.cloudWatchLagWarning());
        json.put("failover_detected", failoverDetected);
        json.put("abnormal_exit", abnormalExit);
        json.put("queries_completed", counters.completed.get());
        json.put("queries_failed", counters.failed.get());
        json.put("failover_recovered", counters.failoverRecovered.get());
        json.put("failover_failed", counters.failoverFailed.get());
        json.put("orphaned_workers", orphanedWorkers);
        json.put("latency_overflow_count", latencyOverflowCount);
        List<Map<String, Object>> stepHistory = new ArrayList<>();
        for (StepRow r : result.stepHistory()) {
            Map<String, Object> srow = new LinkedHashMap<>();
            srow.put("step_index", r.stepIndex());
            srow.put("phase", r.phase().name());
            srow.put("target_sessions", r.targetSessions());
            srow.put("mean_acu", r.meanAcuDuringStep());
            srow.put("end_acu", r.endAcu());
            srow.put("started_at", r.startedAt().toString());
            srow.put("duration_ms", r.duration().toMillis());
            stepHistory.add(srow);
        }
        json.put("step_history", stepHistory);

        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .enable(SerializationFeature.INDENT_OUTPUT);
        Files.writeString(path, mapper.writeValueAsString(json));
    }
}
