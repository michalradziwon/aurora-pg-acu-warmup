package com.aurorawarmup.cli;

import com.aurorawarmup.config.SweepConfig;
import com.aurorawarmup.lazy.LazySweepReportRebuilder;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(
    name = "lazy-sweep-rebuild-report",
    mixinStandardHelpOptions = true,
    description = "Re-render the lazy-sweep compare HTML from the run dirs that "
            + "already exist on disk (e.g. after a sweep crashed mid-run). "
            + "Pure read-only: no AWS calls."
)
public class LazySweepRebuildReportCommand implements Callable<Integer> {

    @Option(names = "--sweep-config", required = true,
            description = "The same YAML the original sweep was run with") Path sweepConfigPath;
    @Option(names = "--output-dir", required = true,
            description = "The output dir from the original sweep, containing run-NN-* subdirs") Path outputDir;
    @Option(names = "--report", required = true,
            description = "Where to write the rebuilt comparison HTML") Path reportPath;
    @Option(names = "--rds-cluster-id", required = true,
            description = "Cluster id used in the report header (no AWS call is made)") String clusterId;
    @Option(names = "--skip-invalid",
            description = "Pass this if the original sweep was run with --skip-invalid, "
                    + "so directory numbering replays correctly.")
    boolean skipInvalid;

    @Override
    public Integer call() throws Exception {
        SweepConfig cfg = SweepConfig.load(sweepConfigPath);
        return new LazySweepReportRebuilder(clusterId, cfg, outputDir, reportPath, skipInvalid).run();
    }
}
