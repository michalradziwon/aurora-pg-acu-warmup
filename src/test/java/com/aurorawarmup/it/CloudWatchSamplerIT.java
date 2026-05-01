package com.aurorawarmup.it;

import com.aurorawarmup.aws.CloudWatchSamplerImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.*;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IT for {@link CloudWatchSamplerImpl} against LocalStack via {@link GenericContainer}
 * (not LocalStackContainer — that one bind-mounts the Docker socket which fails
 * on Colima/Rancher Desktop). Lifted from amq-hammer.
 */
class CloudWatchSamplerIT {

    static final int LS_PORT = 4566;

    @SuppressWarnings("resource")
    static GenericContainer<?> LS = new GenericContainer<>("localstack/localstack:3.8")
            .withEnv("SERVICES", "cloudwatch")
            .withExposedPorts(LS_PORT)
            .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1)
                    .withStartupTimeout(Duration.ofSeconds(120)));

    static CloudWatchClient CW;

    @BeforeAll
    static void start() {
        LS.start();
        String endpoint = "http://" + LS.getHost() + ":" + LS.getMappedPort(LS_PORT);
        CW = CloudWatchClient.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of("us-east-1"))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .build();
    }

    @AfterAll
    static void stop() {
        if (CW != null) CW.close();
        if (LS != null) LS.stop();
    }

    private void seedDatapoint(String clusterId, String metricName, Instant ts,
                               double min, double max, double sum, double count) {
        CW.putMetricData(PutMetricDataRequest.builder()
                .namespace("AWS/RDS")
                .metricData(MetricDatum.builder()
                        .metricName(metricName)
                        .dimensions(Dimension.builder().name("DBClusterIdentifier").value(clusterId).build())
                        .timestamp(ts)
                        .statisticValues(StatisticSet.builder()
                                .minimum(min).maximum(max).sum(sum).sampleCount(count).build())
                        .build())
                .build());
    }

    @Test
    void latestAcuReturnsMostRecentAverage() throws Exception {
        String cluster = "test-cluster-acu";
        Instant now = Instant.now();
        seedDatapoint(cluster, "ServerlessDatabaseCapacity", now.minusSeconds(180), 2.0, 2.0, 2.0, 1.0);
        seedDatapoint(cluster, "ServerlessDatabaseCapacity", now.minusSeconds(60),  7.5, 7.5, 7.5, 1.0);
        Thread.sleep(500);

        CloudWatchSamplerImpl s = new CloudWatchSamplerImpl(CW);
        OptionalDouble v = s.latestAcu(cluster);
        assertThat(v).isPresent();
        assertThat(v.getAsDouble()).isEqualTo(7.5);
    }

    @Test
    void latestAcuEmptyForUnknownCluster() {
        CloudWatchSamplerImpl s = new CloudWatchSamplerImpl(CW);
        assertThat(s.latestAcu("no-such-cluster-" + System.nanoTime())).isEmpty();
    }

    @Test
    void latestMetricPicksStatisticField() throws Exception {
        String cluster = "test-cluster-stats";
        Instant now = Instant.now();
        seedDatapoint(cluster, "DatabaseConnections", now.minusSeconds(60),
                4.0, 16.0, 40.0, 4.0);
        Thread.sleep(500);

        CloudWatchSamplerImpl s = new CloudWatchSamplerImpl(CW);
        assertThat(s.latestMetric(cluster, "DatabaseConnections", "Minimum")).hasValue(4.0);
        assertThat(s.latestMetric(cluster, "DatabaseConnections", "Maximum")).hasValue(16.0);
        assertThat(s.latestMetric(cluster, "DatabaseConnections", "Sum")).hasValue(40.0);
        assertThat(s.latestMetric(cluster, "DatabaseConnections", "SampleCount")).hasValue(4.0);
        assertThat(s.latestMetric(cluster, "DatabaseConnections", "Average")).hasValue(10.0);
    }

    @Test
    void latestAcuWithTimestampReturnsBothFields() throws Exception {
        String cluster = "test-cluster-ts";
        Instant ts = Instant.now().minusSeconds(60);
        seedDatapoint(cluster, "ServerlessDatabaseCapacity", ts, 5.0, 5.0, 5.0, 1.0);
        Thread.sleep(500);

        var got = new CloudWatchSamplerImpl(CW).latestAcuWithTimestamp(cluster);
        assertThat(got).isPresent();
        assertThat(got.get().value()).isEqualTo(5.0);
        // CloudWatch may snap timestamps to its 60-second grid — assert within 2 minutes
        assertThat(got.get().timestamp()).isAfter(ts.minus(Duration.ofMinutes(2)));
        assertThat(got.get().timestamp()).isBefore(ts.plus(Duration.ofMinutes(2)));
    }
}
