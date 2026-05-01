package com.aurorawarmup.sweep;

import com.aurorawarmup.config.SweepConfig;
import com.aurorawarmup.report.CompareReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Executes the cartesian-expanded sweep matrix. For each {@link SweepConfig.RunInstance},
 * invokes the supplied {@link RunExecutor}; on success collects the run dir for the final
 * compare report.
 */
public class SweepRunner {

    private static final Logger LOG = LoggerFactory.getLogger(SweepRunner.class);

    @FunctionalInterface
    public interface RunExecutor {
        int execute(Map<String, Object> runParams, Path runDir) throws Exception;
    }

    private final SweepConfig cfg;
    private final RunExecutor executor;
    private final Duration cooldownOverride;
    private final boolean stopOnFailure;

    public SweepRunner(SweepConfig cfg, RunExecutor executor, Duration cooldownOverride, boolean stopOnFailure) {
        this.cfg = cfg;
        this.executor = executor;
        this.cooldownOverride = cooldownOverride;
        this.stopOnFailure = stopOnFailure;
    }

    public void run(Path outputDir, Path reportPath, List<String> labelBy) throws Exception {
        run(outputDir, reportPath, labelBy, null);
    }

    public void run(Path outputDir, Path reportPath, List<String> labelBy, String sweepConfigName)
            throws Exception {
        Files.createDirectories(outputDir);
        List<SweepConfig.RunInstance> instances = cfg.expand();
        List<Path> runDirs = new ArrayList<>();
        Duration cooldown = cooldownOverride != null ? cooldownOverride : cfg.cooldownBetweenRuns();

        for (int i = 0; i < instances.size(); i++) {
            SweepConfig.RunInstance inst = instances.get(i);
            String subdirName = String.format("run-%02d-%s", i + 1, sanitize(inst.label()));
            Path runDir = outputDir.resolve(subdirName);
            LOG.info("[sweep {}/{}] {} starting", i + 1, instances.size(), inst.label());
            int exit;
            try {
                exit = executor.execute(inst.params(), runDir);
            } catch (Exception e) {
                LOG.error("[sweep {}/{}] failed: {}", i + 1, instances.size(), e.getMessage(), e);
                if (stopOnFailure) throw e;
                continue;
            }
            LOG.info("[sweep {}/{}] done exit={}", i + 1, instances.size(), exit);
            if (exit == 0 || exit == 4) runDirs.add(runDir);
            if (stopOnFailure && exit != 0) break;

            if (i < instances.size() - 1 && !cooldown.isZero()) {
                LOG.info("cooldown between runs: {}", cooldown);
                try { Thread.sleep(cooldown.toMillis()); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
        }

        if (runDirs.isEmpty()) {
            LOG.warn("sweep produced no successful runs; skipping compare report");
            return;
        }
        Path written = new CompareReport().write(
                runDirs, labelBy == null ? List.of() : labelBy, reportPath, sweepConfigName);
        LOG.info("sweep compare report: {}", written);
    }

    private static String sanitize(String label) {
        return label.replaceAll("[^A-Za-z0-9-_]", "_");
    }
}
