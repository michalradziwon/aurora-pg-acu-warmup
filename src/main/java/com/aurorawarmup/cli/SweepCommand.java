package com.aurorawarmup.cli;

import com.aurorawarmup.config.SweepConfig;
import com.aurorawarmup.sweep.SweepRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

@Command(
    name = "sweep",
    mixinStandardHelpOptions = true,
    description = "Run a YAML-driven cartesian matrix of warmup runs and emit a compare report."
)
public class SweepCommand implements Callable<Integer> {

    private static final Logger LOG = LoggerFactory.getLogger(SweepCommand.class);

    // --- Sweep-specific ---
    @Option(names = "--sweep-config", required = true, description = "YAML sweep config (see README)") Path sweepConfigPath;
    @Option(names = "--output-dir", required = true) Path outputDir;
    @Option(names = "--report", required = true, description = "Compare HTML output path") Path reportPath;
    @Option(names = "--sweep-stop-on-failure", defaultValue = "false") boolean stopOnFailure;
    @Option(names = "--sweep-dry-run", defaultValue = "false",
            description = "Print the cartesian expansion and exit without running") boolean dryRun;
    @Option(names = "--label-by", split = ",", description = "Comma-separated keys to label runs by") List<String> labelBy = List.of();
    @Option(names = "--cooldown-between-runs", converter = CliDurationConverter.class,
            description = "Override YAML cooldown between runs") Duration cooldownOverride;

    // --- Connection (mirror RunCommand) ---
    @Option(names = "--jdbc-url", required = true) String jdbcUrl;
    @Option(names = "--jdbc-user", required = true) String jdbcUser;
    @Option(names = "--jdbc-pass", defaultValue = "") String jdbcPass;
    @Option(names = "--wrapper-plugins") String wrapperPlugins;
    @Option(names = "--unsafe-jdbc-driver", defaultValue = "false") boolean unsafeJdbcDriver;

    @Option(names = "--rds-cluster-id", required = true) String clusterId;
    @Option(names = "--aws-region", defaultValue = "us-west-2") String awsRegion;

    @Override
    public Integer call() throws Exception {
        SweepConfig cfg = SweepConfig.load(sweepConfigPath);
        List<SweepConfig.RunInstance> instances = cfg.expand();
        LOG.info("sweep matrix expanded to {} runs", instances.size());
        for (int i = 0; i < instances.size(); i++) {
            LOG.info("  run {}: label={} params={}", i + 1, instances.get(i).label(), instances.get(i).params());
        }
        if (dryRun) {
            System.out.println("Dry run: " + instances.size() + " runs would execute. Exiting.");
            return 0;
        }

        SweepRunner.RunExecutor executor = (params, runDir) -> {
            List<String> args = new ArrayList<>();
            args.add("--jdbc-url"); args.add(jdbcUrl);
            args.add("--jdbc-user"); args.add(jdbcUser);
            if (jdbcPass != null && !jdbcPass.isEmpty()) { args.add("--jdbc-pass"); args.add(jdbcPass); }
            if (wrapperPlugins != null) { args.add("--wrapper-plugins"); args.add(wrapperPlugins); }
            if (unsafeJdbcDriver) args.add("--unsafe-jdbc-driver");
            args.add("--rds-cluster-id"); args.add(clusterId);
            args.add("--aws-region"); args.add(awsRegion);

            // Apply sweep params last so they override base
            Map<String, Object> merged = new LinkedHashMap<>(params);
            for (Map.Entry<String, Object> e : merged.entrySet()) {
                Object v = e.getValue();
                if (v instanceof Boolean b) {
                    if (b) args.add("--" + e.getKey());
                } else {
                    args.add("--" + e.getKey());
                    args.add(String.valueOf(v));
                }
            }
            // Override output dir to per-run subdir
            args.add("--output-dir"); args.add(runDir.toString());

            LOG.debug("invoking RunCommand with args: {}", args);
            return new CommandLine(new RunCommand())
                    .setExecutionExceptionHandler((ex, cmd, parseResult) -> {
                        LOG.error("RunCommand failed: {}", ex.getMessage(), ex);
                        return 1;
                    })
                    .execute(args.toArray(new String[0]));
        };

        SweepRunner runner = new SweepRunner(cfg, executor, cooldownOverride, stopOnFailure);
        runner.run(outputDir, reportPath, labelBy, sweepConfigPath.getFileName().toString());
        return 0;
    }
}
