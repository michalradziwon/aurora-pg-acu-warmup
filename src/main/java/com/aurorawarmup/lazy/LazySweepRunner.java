package com.aurorawarmup.lazy;

import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.config.ConfigException;
import com.aurorawarmup.config.SweepConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cartesian-sweep executor for the {@code lazy-acu-adjustment} mode. Extracted
 * from {@link com.aurorawarmup.cli.LazySweepCommand} so integration tests can
 * drive the full sweep against in-memory {@link RdsClient} +
 * {@link CloudWatchSampler} stubs without spinning up real AWS SDK clients.
 *
 * <p>The runner reads the {@link SweepConfig}, expands the cartesian, runs
 * {@link LazyAcuAdjustmentRunner} per point into a {@code run-NN-<label>}
 * subdirectory, and emits a {@link LazyAcuCompareReport} aggregating the
 * successful runs.</p>
 */
public final class LazySweepRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LazySweepRunner.class);

    private final String clusterId;
    private final RdsClient rds;
    private final CloudWatchSampler cw;
    private final SweepConfig cfg;
    private final Path outputDir;
    private final Path reportPath;
    private final Duration cooldownOverride;
    private final boolean skipInvalid;

    /** Back-compat: refuse-to-start on any invalid permutation (skipInvalid=false). */
    public LazySweepRunner(String clusterId, RdsClient rds, CloudWatchSampler cw,
                           SweepConfig cfg, Path outputDir, Path reportPath,
                           Duration cooldownOverride) {
        this(clusterId, rds, cw, cfg, outputDir, reportPath, cooldownOverride, false);
    }

    public LazySweepRunner(String clusterId, RdsClient rds, CloudWatchSampler cw,
                           SweepConfig cfg, Path outputDir, Path reportPath,
                           Duration cooldownOverride, boolean skipInvalid) {
        this.clusterId = clusterId;
        this.rds = rds;
        this.cw = cw;
        this.cfg = cfg;
        this.outputDir = outputDir;
        this.reportPath = reportPath;
        this.cooldownOverride = cooldownOverride;
        this.skipInvalid = skipInvalid;
    }

    public int run() throws Exception {
        Duration cooldown = cooldownOverride != null ? cooldownOverride : cfg.cooldownBetweenRuns();
        List<SweepConfig.RunInstance> allInstances = cfg.expand();
        LOG.info("lazy-sweep matrix expanded to {} runs", allInstances.size());

        // Validate every cartesian point UPFRONT before creating any directories
        // or running anything. Behavior depends on skipInvalid:
        //   - false (default): if ANY point is invalid, throw and don't create outputDir.
        //   - true:            drop invalid points, log them clearly, run the rest.
        Partitioned p = partition(allInstances);
        if (!p.invalid.isEmpty()) {
            if (!skipInvalid) {
                throw new ConfigException(invalidMessage(p.invalid, allInstances.size())
                        + "\n\nPass --skip-invalid to drop these points and run the remaining "
                        + p.valid.size() + ".");
            }
            LOG.warn("=== lazy-sweep: SKIPPING {} INVALID PERMUTATION(S) (--skip-invalid set) ===",
                    p.invalid.size());
            for (Failure f : p.invalid) {
                LOG.warn("  SKIPPED [{}/{}] {} — {}",
                        f.index, allInstances.size(), f.label, f.reason);
            }
            LOG.warn("=== END SKIPPED LIST — proceeding with {} valid run(s) ===", p.valid.size());
        }
        if (p.valid.isEmpty()) {
            throw new ConfigException("lazy-sweep: every matrix combination is invalid; nothing to run.");
        }

        // Print every run that WILL execute, line by line, so the operator can
        // sanity-check the plan against expectations before we start burning AWS time.
        LOG.info("=== lazy-sweep: PLAN — {} run(s) will execute ===", p.valid.size());
        for (int i = 0; i < p.valid.size(); i++) {
            LOG.info("  [{}/{}] {}", i + 1, p.valid.size(), p.valid.get(i).label());
        }
        LOG.info("=== END PLAN — starting now ===");

        List<SweepConfig.RunInstance> instances = p.valid;
        Files.createDirectories(outputDir);
        Instant sweepStartedAt = Instant.now();
        List<Path> runDirs = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        List<Map<String, Object>> runParams = new ArrayList<>();
        for (int i = 0; i < instances.size(); i++) {
            SweepConfig.RunInstance inst = instances.get(i);
            String subdir = String.format("run-%02d-%s", i + 1, sanitize(inst.label()));
            Path runDir = outputDir.resolve(subdir);
            Files.createDirectories(runDir);

            LazyAcuParams params = paramsFrom(inst.params());
            LOG.info("[lazy-sweep {}/{}] {} starting params={}",
                    i + 1, instances.size(), inst.label(), inst.params());
            int rc = new LazyAcuAdjustmentRunner(clusterId, params, rds, cw, runDir).run();
            LOG.info("[lazy-sweep {}/{}] done exit={}", i + 1, instances.size(), rc);
            if (rc == 0) {
                runDirs.add(runDir);
                labels.add(inst.label());
                runParams.add(new LinkedHashMap<>(inst.varyingParams()));
            }
            if (i < instances.size() - 1 && !cooldown.isZero()) {
                LOG.info("cooldown between runs: {}", cooldown);
                try { Thread.sleep(cooldown.toMillis()); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
        }
        Instant sweepFinishedAt = Instant.now();

        if (runDirs.isEmpty()) {
            LOG.warn("lazy-sweep produced no successful runs; skipping compare report");
            return 1;
        }
        Path written = renderCompareReport(clusterId, cfg, outputDir, reportPath,
                runDirs, labels, runParams,
                sweepStartedAt.toString(), sweepFinishedAt.toString());
        LOG.info("lazy-sweep compare report: {}", written);
        return 0;
    }

    /**
     * Render the lazy-sweep compare HTML for a fixed set of completed run dirs.
     * Extracted so the rebuild-only path ({@link LazySweepReportRebuilder}) can
     * produce a SweepContext bit-identical to a live sweep's, modulo the runs
     * that were absent on disk.
     *
     * @param startedAt ISO-8601 string for the sweep start (best-effort: live
     *                  runs use {@code Instant.now()} at the start of the sweep;
     *                  the rebuilder approximates from filesystem mtimes).
     * @param finishedAt analogous best-effort string for sweep end.
     */
    static Path renderCompareReport(String clusterId, SweepConfig cfg,
                                    Path outputDir, Path reportPath,
                                    List<Path> runDirs, List<String> labels,
                                    List<Map<String, Object>> runParams,
                                    String startedAt, String finishedAt) throws IOException {
        List<LazyAcuCompareReport.SweepContext.Axis> axes = new ArrayList<>();
        for (Map.Entry<String, List<Object>> e : cfg.matrix().entrySet()) {
            axes.add(new LazyAcuCompareReport.SweepContext.Axis(e.getKey(), e.getValue()));
        }
        String sweepId = outputDir.getFileName() == null ? "lazy-sweep" : outputDir.getFileName().toString();
        LazyAcuCompareReport.SweepContext ctx = new LazyAcuCompareReport.SweepContext(
                clusterId, sweepId, sweepId,
                startedAt, finishedAt,
                axes, runParams);
        return new LazyAcuCompareReport().write(runDirs, labels, reportPath, ctx);
    }

    /** Split instances into the ones whose params validate vs. ones that don't. */
    record Partitioned(List<SweepConfig.RunInstance> valid, List<Failure> invalid) {}
    record Failure(int index, String label, String reason) {}

    static Partitioned partition(List<SweepConfig.RunInstance> instances) {
        List<SweepConfig.RunInstance> valid = new ArrayList<>();
        List<Failure> invalid = new ArrayList<>();
        for (int i = 0; i < instances.size(); i++) {
            SweepConfig.RunInstance inst = instances.get(i);
            try {
                paramsFrom(inst.params());
                valid.add(inst);
            } catch (ConfigException ce) {
                invalid.add(new Failure(i + 1, inst.label(), ce.getMessage()));
            } catch (RuntimeException re) {
                invalid.add(new Failure(i + 1, inst.label(),
                        re.getClass().getSimpleName() + ": " + re.getMessage()));
            }
        }
        return new Partitioned(valid, invalid);
    }

    /** Multi-line ConfigException message used both in fail-fast mode and in tests. */
    static String invalidMessage(List<Failure> failures, int totalSize) {
        StringBuilder sb = new StringBuilder("lazy-sweep matrix has ")
                .append(failures.size()).append(" invalid combination(s) (of ")
                .append(totalSize).append(" total) — refusing to start. Failures:");
        for (Failure f : failures) {
            sb.append(String.format("%n  [%d/%d] %s — %s", f.index, totalSize, f.label, f.reason));
        }
        return sb.toString();
    }

    static LazyAcuParams paramsFrom(Map<String, Object> p) {
        return new LazyAcuParams(
                asDouble(p.get("acu-range-min")),
                asDouble(p.get("acu-range-max")),
                asDouble(p.get("acu-warmed")),
                asDouble(p.get("acu-drop-max")),
                SweepConfig.parseDuration(String.valueOf(p.getOrDefault("settle-duration", "10m"))),
                SweepConfig.parseDuration(String.valueOf(p.getOrDefault("phase-timeout", "60m"))));
    }

    private static double asDouble(Object o) {
        if (o == null) throw new ConfigException("missing required lazy-sweep param");
        if (o instanceof Number n) return n.doubleValue();
        return Double.parseDouble(o.toString());
    }

    static String sanitize(String s) { return s.replaceAll("[^A-Za-z0-9-_]", "_"); }
}
