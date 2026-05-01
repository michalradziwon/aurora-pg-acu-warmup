package com.aurorawarmup.cli;

import com.aurorawarmup.aws.CloudWatchSamplerImpl;
import com.aurorawarmup.aws.RdsClientImpl;
import com.aurorawarmup.config.SweepConfig;
import com.aurorawarmup.lazy.LazySweepRunner;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.rds.RdsClient;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;

@Command(
    name = "lazy-sweep",
    mixinStandardHelpOptions = true,
    description = "Cartesian sweep over lazy-acu-adjustment params; emits per-run dirs + a comparison HTML."
)
public class LazySweepCommand implements Callable<Integer> {

    @Option(names = "--sweep-config", required = true) Path sweepConfigPath;
    @Option(names = "--output-dir", required = true) Path outputDir;
    @Option(names = "--report", required = true,
            description = "Comparison HTML output path") Path reportPath;
    @Option(names = "--cooldown-between-runs", converter = CliDurationConverter.class)
    Duration cooldownOverride;

    @Option(names = "--rds-cluster-id", required = true) String clusterId;
    @Option(names = "--aws-region", defaultValue = "us-west-2") String awsRegion;

    @Option(names = "--skip-invalid",
            description = "If the matrix expands to combinations that violate LazyAcuParams "
                    + "(e.g. acu-drop-max < acu-range-min), drop only those points and proceed "
                    + "with the rest. Default: refuse to start when any combination is invalid.")
    boolean skipInvalid;

    @Override
    public Integer call() throws Exception {
        SweepConfig cfg = SweepConfig.load(sweepConfigPath);
        try (RdsClient rdsSdk = RdsClient.builder().region(Region.of(awsRegion)).build();
             CloudWatchClient cwSdk = CloudWatchClient.builder().region(Region.of(awsRegion)).build()) {
            return new LazySweepRunner(
                    clusterId,
                    new RdsClientImpl(rdsSdk),
                    new CloudWatchSamplerImpl(cwSdk),
                    cfg, outputDir, reportPath, cooldownOverride, skipInvalid).run();
        }
    }
}
