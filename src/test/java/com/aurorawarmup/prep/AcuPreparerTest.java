package com.aurorawarmup.prep;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AcuPreparerTest {

    @Test
    void cooldownExitsEarlyWhenConverged() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(any())).thenReturn(new AcuConfig(1.0, 16.0));
        CloudWatchSampler cw = mock(CloudWatchSampler.class);
        Queue<Double> readings = new ConcurrentLinkedQueue<>(List.of(7.0, 3.0, 1.1, 1.0, 1.0));
        when(cw.latestAcu(eq("c"))).thenAnswer(i -> {
            Double v = readings.poll(); return v == null ? OptionalDouble.of(1.0) : OptionalDouble.of(v);
        });

        List<AcuTrajectoryRow> rows = new ArrayList<>();
        Consumer<AcuTrajectoryRow> sink = rows::add;

        AcuPreparer p = new AcuPreparer(rds, cw, Duration.ZERO, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        p.cooldown("c", 1.0, Duration.ofMinutes(5), sink);

        verify(rds).modifyCluster(eq("c"), eq(1.0), eq(1.0));
        verify(rds).modifyCluster(eq("c"), eq(1.0), eq(16.0));
        assertThat(rows).isNotEmpty();
        assertThat(rows.get(rows.size() - 1).actualAcu()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.5));
    }

    @Test
    void applyConfiguredBandModifiesClusterWhenValuesDiffer() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(any())).thenReturn(new AcuConfig(1.0, 32.0));

        AcuPreparer p = new AcuPreparer(rds, mock(CloudWatchSampler.class), Duration.ZERO,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        AcuConfig original = p.applyConfiguredBand("c", 2.0, 8.0);

        verify(rds).modifyCluster(eq("c"), eq(2.0), eq(8.0));
        assertThat(original).isEqualTo(new AcuConfig(1.0, 32.0));
    }

    @Test
    void applyConfiguredBandSkipsModifyWhenValuesMatch() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(any())).thenReturn(new AcuConfig(2.0, 8.0));

        AcuPreparer p = new AcuPreparer(rds, mock(CloudWatchSampler.class), Duration.ZERO,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        AcuConfig original = p.applyConfiguredBand("c", 2.0, 8.0);

        verify(rds, never()).modifyCluster(any(), eq(2.0), eq(8.0));
        assertThat(original).isEqualTo(new AcuConfig(2.0, 8.0));
    }

    @Test
    void restoreBandCallsModifyClusterWithOriginal() {
        RdsClient rds = mock(RdsClient.class);

        AcuPreparer p = new AcuPreparer(rds, mock(CloudWatchSampler.class), Duration.ZERO,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        p.restoreBand("c", new AcuConfig(3.0, 16.0));

        verify(rds).modifyCluster(eq("c"), eq(3.0), eq(16.0));
    }

    @Test
    void timesOutWithoutConverging() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(any())).thenReturn(new AcuConfig(1.0, 16.0));
        CloudWatchSampler cw = mock(CloudWatchSampler.class);
        when(cw.latestAcu(any())).thenReturn(OptionalDouble.of(7.0));

        AcuPreparer p = new AcuPreparer(rds, cw, Duration.ZERO, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        p.cooldown("c", 1.0, Duration.ZERO, r -> {});

        verify(rds).modifyCluster(eq("c"), eq(1.0), eq(16.0));
    }
}
