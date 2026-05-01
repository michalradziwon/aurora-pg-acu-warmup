package com.aurorawarmup.lazy;

import com.aurorawarmup.config.ConfigException;
import com.aurorawarmup.config.SweepConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only counterpart to {@link LazySweepRunner}: re-renders the lazy-sweep
 * compare HTML from whichever per-run subdirectories already exist on disk.
 *
 * <p>Use case: a {@code lazy-sweep} crashed mid-run (auth-token expiry,
 * SIGKILL, etc.) but the first N of M runs persisted their full artifacts
 * ({@code lazy-acu-summary.json} + {@code lazy-acu-trajectory.csv}). Pointing
 * this rebuilder at the same {@link SweepConfig} YAML and the same output
 * directory produces a compare report covering the surviving runs, without
 * making any AWS calls.</p>
 *
 * <p>Run-dir matching is deterministic: the same matrix expansion
 * (with the same {@code skipInvalid} flag value the original sweep used) is
 * replayed, the same {@code run-NN-{sanitized-label}} names are computed, and
 * each is checked for the two required artifacts before being included.
 * Sweep-level {@code started_at} / {@code finished_at} are approximated from
 * the file mtimes of the present run dirs (live sweeps use wall-clock
 * snapshots, which aren't recoverable from artifacts alone).</p>
 */
public final class LazySweepReportRebuilder {

    private static final Logger LOG = LoggerFactory.getLogger(LazySweepReportRebuilder.class);

    private final String clusterId;
    private final SweepConfig cfg;
    private final Path outputDir;
    private final Path reportPath;
    private final boolean skipInvalid;

    public LazySweepReportRebuilder(String clusterId, SweepConfig cfg,
                                    Path outputDir, Path reportPath,
                                    boolean skipInvalid) {
        this.clusterId = clusterId;
        this.cfg = cfg;
        this.outputDir = outputDir;
        this.reportPath = reportPath;
        this.skipInvalid = skipInvalid;
    }

    public int run() throws IOException {
        if (!Files.isDirectory(outputDir)) {
            throw new ConfigException("lazy-sweep-rebuild-report: --output-dir does not exist: " + outputDir);
        }
        List<SweepConfig.RunInstance> allInstances = cfg.expand();
        LOG.info("lazy-sweep-rebuild-report: matrix expanded to {} runs", allInstances.size());

        // Replay the same partition logic the live sweep uses, so directory
        // numbering matches what was produced on disk.
        LazySweepRunner.Partitioned p = LazySweepRunner.partition(allInstances);
        if (!p.invalid().isEmpty() && !skipInvalid) {
            throw new ConfigException(LazySweepRunner.invalidMessage(p.invalid(), allInstances.size())
                    + "\n\nPass --skip-invalid if the original sweep was run with --skip-invalid.");
        }
        List<SweepConfig.RunInstance> instances = p.valid();
        if (instances.isEmpty()) {
            throw new ConfigException("lazy-sweep-rebuild-report: no valid matrix combinations to rebuild from.");
        }

        List<Path> runDirs = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        List<Map<String, Object>> runParams = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        for (int i = 0; i < instances.size(); i++) {
            SweepConfig.RunInstance inst = instances.get(i);
            String subdir = String.format("run-%02d-%s", i + 1, LazySweepRunner.sanitize(inst.label()));
            Path runDir = outputDir.resolve(subdir);
            Path summary = runDir.resolve("lazy-acu-summary.json");
            Path trajectory = runDir.resolve("lazy-acu-trajectory.csv");
            if (Files.isRegularFile(summary) && Files.isRegularFile(trajectory)) {
                runDirs.add(runDir);
                labels.add(inst.label());
                runParams.add(new LinkedHashMap<>(inst.varyingParams()));
                LOG.info("[rebuild {}/{}] FOUND  {}", i + 1, instances.size(), subdir);
            } else {
                String why = !Files.isDirectory(runDir) ? "dir missing"
                        : !Files.isRegularFile(summary) ? "lazy-acu-summary.json missing (run did not finish)"
                        : "lazy-acu-trajectory.csv missing";
                LOG.warn("[rebuild {}/{}] SKIP   {} — {}", i + 1, instances.size(), subdir, why);
                missing.add(subdir);
            }
        }

        if (runDirs.isEmpty()) {
            LOG.error("lazy-sweep-rebuild-report: no completed run dirs found under {}; nothing to render",
                    outputDir);
            return 1;
        }

        String startedAt = oldestMtime(runDirs).toString();
        String finishedAt = newestMtime(runDirs).toString();

        Path written = LazySweepRunner.renderCompareReport(clusterId, cfg, outputDir, reportPath,
                runDirs, labels, runParams, startedAt, finishedAt);
        LOG.info("lazy-sweep-rebuild-report: wrote compare report covering {} of {} runs ({} missing) -> {}",
                runDirs.size(), instances.size(), missing.size(), written);
        return 0;
    }

    private static Instant oldestMtime(List<Path> dirs) throws IOException {
        Instant oldest = null;
        for (Path d : dirs) {
            Instant t = Files.getLastModifiedTime(d).toInstant();
            if (oldest == null || t.isBefore(oldest)) oldest = t;
        }
        return oldest;
    }

    private static Instant newestMtime(List<Path> dirs) throws IOException {
        Instant newest = null;
        for (Path d : dirs) {
            Instant t = Files.getLastModifiedTime(d).toInstant();
            if (newest == null || t.isAfter(newest)) newest = t;
        }
        return newest;
    }
}
