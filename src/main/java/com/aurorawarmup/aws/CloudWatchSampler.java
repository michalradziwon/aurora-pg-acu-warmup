package com.aurorawarmup.aws;

import java.time.Instant;
import java.util.Optional;
import java.util.OptionalDouble;

public interface CloudWatchSampler {
    OptionalDouble latestAcu(String clusterId);
    OptionalDouble latestMetric(String clusterId, String metricName, String statistic);

    /**
     * Returns the most recent ACU datapoint with its CloudWatch timestamp.
     * The orchestrator dedups by timestamp so a 30s sub-poll loop doesn't
     * count the same 60s-granularity datapoint twice toward convergence.
     */
    Optional<TimestampedSample> latestAcuWithTimestamp(String clusterId);

    /**
     * Same as {@link #latestMetric} but queries with the {@code DBInstanceIdentifier}
     * dimension instead of {@code DBClusterIdentifier}. Used for Performance
     * Insights metrics ({@code DBLoad}, {@code ActiveTransactions}) which AWS
     * publishes only at the per-instance level — querying them with the
     * cluster dimension returns zero datapoints even when PI is enabled.
     *
     * <p>Default returns empty so callers using mocks that haven't been
     * updated still compile and silently fall through to "no data".</p>
     */
    default OptionalDouble latestMetricForInstance(String instanceId, String metricName, String statistic) {
        return OptionalDouble.empty();
    }

    record TimestampedSample(Instant timestamp, double value) {}
}
