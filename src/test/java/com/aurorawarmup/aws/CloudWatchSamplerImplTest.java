package com.aurorawarmup.aws;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.*;

import java.time.Instant;
import java.util.List;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CloudWatchSamplerImplTest {

    @Test
    void latestAcuReturnsMostRecentAverage() {
        CloudWatchClient sdk = mock(CloudWatchClient.class);
        Instant t1 = Instant.parse("2026-04-23T14:30:00Z");
        Instant t2 = Instant.parse("2026-04-23T14:30:15Z");
        when(sdk.getMetricStatistics(any(GetMetricStatisticsRequest.class)))
                .thenReturn(GetMetricStatisticsResponse.builder()
                        .datapoints(
                                Datapoint.builder().timestamp(t1).average(5.0).build(),
                                Datapoint.builder().timestamp(t2).average(7.5).build())
                        .build());
        CloudWatchSamplerImpl s = new CloudWatchSamplerImpl(sdk);
        OptionalDouble v = s.latestAcu("cluster-1");
        assertThat(v).hasValue(7.5);
    }

    @Test
    void latestAcuEmptyWhenNoDatapoints() {
        CloudWatchClient sdk = mock(CloudWatchClient.class);
        when(sdk.getMetricStatistics(any(GetMetricStatisticsRequest.class)))
                .thenReturn(GetMetricStatisticsResponse.builder().datapoints(List.of()).build());
        assertThat(new CloudWatchSamplerImpl(sdk).latestAcu("cluster-1")).isEmpty();
    }
}
