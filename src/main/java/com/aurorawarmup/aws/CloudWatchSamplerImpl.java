package com.aurorawarmup.aws;

import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.*;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.OptionalDouble;

public class CloudWatchSamplerImpl implements CloudWatchSampler {

    private final CloudWatchClient sdk;

    public CloudWatchSamplerImpl(CloudWatchClient sdk) { this.sdk = sdk; }

    @Override public OptionalDouble latestAcu(String clusterId) {
        return latestMetric(clusterId, "ServerlessDatabaseCapacity", "Average");
    }

    @Override public OptionalDouble latestMetric(String clusterId, String metricName, String statistic) {
        return latestMetricWithDimension("DBClusterIdentifier", clusterId, metricName, statistic);
    }

    @Override public OptionalDouble latestMetricForInstance(String instanceId, String metricName, String statistic) {
        return latestMetricWithDimension("DBInstanceIdentifier", instanceId, metricName, statistic);
    }

    private OptionalDouble latestMetricWithDimension(String dimensionName, String dimensionValue,
                                                     String metricName, String statistic) {
        Instant now = Instant.now();
        GetMetricStatisticsResponse resp = sdk.getMetricStatistics(GetMetricStatisticsRequest.builder()
                .namespace("AWS/RDS")
                .metricName(metricName)
                .dimensions(Dimension.builder().name(dimensionName).value(dimensionValue).build())
                .startTime(now.minus(Duration.ofMinutes(5)))
                .endTime(now)
                .period(60)
                .statistics(Statistic.fromValue(statistic))
                .build());
        return resp.datapoints().stream()
                .max(Comparator.comparing(Datapoint::timestamp))
                .map(dp -> switch (statistic) {
                    case "Minimum" -> dp.minimum();
                    case "Maximum" -> dp.maximum();
                    case "Sum" -> dp.sum();
                    case "SampleCount" -> dp.sampleCount();
                    default -> dp.average();
                })
                .map(OptionalDouble::of).orElse(OptionalDouble.empty());
    }

    @Override
    public Optional<TimestampedSample> latestAcuWithTimestamp(String clusterId) {
        Instant now = Instant.now();
        GetMetricStatisticsResponse resp = sdk.getMetricStatistics(GetMetricStatisticsRequest.builder()
                .namespace("AWS/RDS")
                .metricName("ServerlessDatabaseCapacity")
                .dimensions(Dimension.builder().name("DBClusterIdentifier").value(clusterId).build())
                .startTime(now.minus(Duration.ofMinutes(5)))
                .endTime(now)
                .period(60)
                .statistics(Statistic.AVERAGE)
                .build());
        return resp.datapoints().stream()
                .max(Comparator.comparing(Datapoint::timestamp))
                .map(dp -> new TimestampedSample(dp.timestamp(), dp.average()));
    }
}
