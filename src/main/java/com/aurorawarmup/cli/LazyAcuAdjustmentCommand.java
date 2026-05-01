package com.aurorawarmup.cli;

import com.aurorawarmup.aws.CloudWatchSamplerImpl;
import com.aurorawarmup.aws.RdsClientImpl;
import com.aurorawarmup.lazy.LazyAcuAdjustmentRunner;
import com.aurorawarmup.lazy.LazyAcuParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.rds.RdsClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;

@Command(
    name = "lazy-acu-adjustment",
    mixinStandardHelpOptions = true,
    description = "Characterize Aurora ACU pacing through a 5-phase control-plane experiment "
                + "(no JDBC load): FLOOR -> WARMUP -> DROP -> SETTLE -> RESTORE."
)
public class LazyAcuAdjustmentCommand implements Callable<Integer> {

    private static final Logger LOG = LoggerFactory.getLogger(LazyAcuAdjustmentCommand.class);

    @Option(names = "--rds-cluster-id", required = true) String clusterId;
    @Option(names = "--aws-region", defaultValue = "us-west-2") String awsRegion;

    @Option(names = "--acu-range-min", required = true) double rangeMin;
    @Option(names = "--acu-range-max", required = true) double rangeMax;
    @Option(names = "--acu-warmed", required = true) double warmed;
    @Option(names = "--acu-drop-max", required = true) double dropMax;

    @Option(names = "--settle-duration", defaultValue = "10m", converter = CliDurationConverter.class)
    Duration settleDuration;
    @Option(names = "--phase-timeout", defaultValue = "60m", converter = CliDurationConverter.class)
    Duration phaseTimeout;

    @Option(names = "--output-dir", required = true) Path outputDir;
    @Option(names = "--yes", defaultValue = "false",
            description = "Skip confirmation prompt (always yes for now -- reserved for future)")
    boolean yes;

    @Override
    public Integer call() throws Exception {
        // ConfigException thrown here (from compact constructor) is mapped to exit 2 by Main.
        LazyAcuParams params = new LazyAcuParams(rangeMin, rangeMax, warmed, dropMax,
                settleDuration, phaseTimeout);
        Files.createDirectories(outputDir);

        try (RdsClient rdsSdk = RdsClient.builder().region(Region.of(awsRegion)).build();
             CloudWatchClient cwSdk = CloudWatchClient.builder().region(Region.of(awsRegion)).build()) {

            RdsClientImpl rds = new RdsClientImpl(rdsSdk);
            CloudWatchSamplerImpl cw = new CloudWatchSamplerImpl(cwSdk);

            LazyAcuAdjustmentRunner runner = new LazyAcuAdjustmentRunner(clusterId, params, rds, cw, outputDir);
            return runner.run();
        }
    }
}
