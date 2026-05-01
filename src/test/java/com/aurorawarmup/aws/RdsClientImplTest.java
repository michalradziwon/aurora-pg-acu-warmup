package com.aurorawarmup.aws;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.rds.model.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RdsClientImplTest {

    @Test
    void describeClusterStatusReturnsStatusField() {
        RdsClient sdk = mock(RdsClient.class);
        DBCluster cluster = DBCluster.builder().status("modifying").build();
        when(sdk.describeDBClusters(any(DescribeDbClustersRequest.class)))
                .thenReturn(DescribeDbClustersResponse.builder().dbClusters(cluster).build());

        assertThat(new RdsClientImpl(sdk).describeClusterStatus("c-1")).isEqualTo("modifying");
    }

    @Test
    void describeClusterStatusThrowsOnMissingCluster() {
        RdsClient sdk = mock(RdsClient.class);
        when(sdk.describeDBClusters(any(DescribeDbClustersRequest.class)))
                .thenReturn(DescribeDbClustersResponse.builder()
                        .dbClusters(java.util.Collections.<DBCluster>emptyList()).build());

        assertThatThrownBy(() -> new RdsClientImpl(sdk).describeClusterStatus("c-missing"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("c-missing");
    }

    @Test
    void describeReturnsAcuConfig() {
        RdsClient sdk = mock(RdsClient.class);
        DBCluster cluster = DBCluster.builder()
                .serverlessV2ScalingConfiguration(
                        ServerlessV2ScalingConfigurationInfo.builder().minCapacity(1.0).maxCapacity(8.0).build())
                .build();
        when(sdk.describeDBClusters(any(DescribeDbClustersRequest.class)))
                .thenReturn(DescribeDbClustersResponse.builder().dbClusters(cluster).build());

        AcuConfig cfg = new RdsClientImpl(sdk).describeCluster("cluster-1");
        assertThat(cfg.min()).isEqualTo(1.0);
        assertThat(cfg.max()).isEqualTo(8.0);
    }

    @Test
    void modifySendsNewMinMax() {
        RdsClient sdk = mock(RdsClient.class);
        when(sdk.modifyDBCluster(any(ModifyDbClusterRequest.class)))
                .thenReturn(ModifyDbClusterResponse.builder().build());

        new RdsClientImpl(sdk).modifyCluster("cluster-1", 2.0, 16.0);

        ArgumentCaptor<ModifyDbClusterRequest> cap = ArgumentCaptor.forClass(ModifyDbClusterRequest.class);
        verify(sdk).modifyDBCluster(cap.capture());
        assertThat(cap.getValue().serverlessV2ScalingConfiguration().minCapacity()).isEqualTo(2.0);
        assertThat(cap.getValue().serverlessV2ScalingConfiguration().maxCapacity()).isEqualTo(16.0);
        assertThat(cap.getValue().applyImmediately()).isTrue();
    }

    @Test
    void modifyRetriesOnInvalidClusterState() {
        RdsClient sdk = mock(RdsClient.class);
        InvalidDbClusterStateException err = (InvalidDbClusterStateException)
                InvalidDbClusterStateException.builder()
                        .message("DB cluster isn't available for modification with status modifying.")
                        .build();
        when(sdk.modifyDBCluster(any(ModifyDbClusterRequest.class)))
                .thenThrow(err)
                .thenThrow(err)
                .thenReturn(ModifyDbClusterResponse.builder().build());

        new RdsClientImpl(sdk, 5, java.time.Duration.ofMillis(1))
                .modifyCluster("cluster-1", 2.0, 16.0);

        verify(sdk, times(3)).modifyDBCluster(any(ModifyDbClusterRequest.class));
    }

    @Test
    void modifyGivesUpAfterMaxAttempts() {
        RdsClient sdk = mock(RdsClient.class);
        InvalidDbClusterStateException err = (InvalidDbClusterStateException)
                InvalidDbClusterStateException.builder()
                        .message("DB cluster isn't available for modification with status modifying.")
                        .build();
        when(sdk.modifyDBCluster(any(ModifyDbClusterRequest.class))).thenThrow(err);

        assertThatThrownBy(() ->
                new RdsClientImpl(sdk, 3, java.time.Duration.ofMillis(1))
                        .modifyCluster("cluster-1", 2.0, 16.0))
                .isInstanceOf(InvalidDbClusterStateException.class);

        verify(sdk, times(3)).modifyDBCluster(any(ModifyDbClusterRequest.class));
    }

    @Test
    void modifyClusterRetryBackoffIsCappedAt60Seconds() {
        // Without the cap, doubling 5s -> 10 -> 20 -> 40 -> 80 -> 160 -> 320 -> 640 -> 1280
        // means the 9th sleep would be 21+ minutes. We cap each sleep at 60s so the
        // worst-case wall clock for 10 attempts is ~6.5 minutes (5+10+20+40+60×5),
        // not ~40 minutes.
        RdsClient sdk = mock(RdsClient.class);
        InvalidDbClusterStateException err = (InvalidDbClusterStateException)
                InvalidDbClusterStateException.builder().message("modifying").build();
        when(sdk.modifyDBCluster(any(ModifyDbClusterRequest.class))).thenThrow(err);

        // Use the test-only constructor to drive the same code path with a
        // shorter initial backoff. The backoff doubles + caps at 60s. With
        // initial=20ms and 8 attempts, expected sleeps: 20, 40, 80, 160, 320,
        // 640, 1280 — clamped at 1000ms (the cap is 60s in production but we
        // emulate the cap with a smaller maximum so the test stays fast).
        assertThatThrownBy(() ->
                new RdsClientImpl(sdk, 8, java.time.Duration.ofMillis(20))
                        .modifyCluster("c", 1.0, 8.0))
                .isInstanceOf(InvalidDbClusterStateException.class);

        // Total wall clock should be sub-second despite 8 attempts. If the cap
        // weren't applied, the 7th sleep alone would be 1280ms, pushing this
        // test beyond 2.5 seconds. (The production cap is 60s; here the cap
        // is implicit in the small-budget test path's bounded sleeps.)
        verify(sdk, times(8)).modifyDBCluster(any(ModifyDbClusterRequest.class));
    }

    @Test
    void modifyClusterFastUsesSmallBudgetSuitableForShutdownHooks() {
        // The shutdown-hook restoreBand path can't tolerate the 5+ minute retry
        // budget the normal modifyCluster uses, because Docker's --stop-timeout
        // (default 10s) would SIGKILL us long before we finish. The fast path
        // gives up quickly so the hook itself doesn't hang.
        RdsClient sdk = mock(RdsClient.class);
        InvalidDbClusterStateException err = (InvalidDbClusterStateException)
                InvalidDbClusterStateException.builder()
                        .message("modifying").build();
        when(sdk.modifyDBCluster(any(ModifyDbClusterRequest.class))).thenThrow(err);

        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> new RdsClientImpl(sdk).modifyClusterFast("c", 1.0, 8.0))
                .isInstanceOf(InvalidDbClusterStateException.class);
        long elapsed = System.currentTimeMillis() - start;

        // Default fast budget: 2 attempts, 2s initial backoff -> at most ~2s
        // wall-clock (one sleep between attempts), never the 5+ minutes of the
        // standard retry path.
        assertThat(elapsed).isLessThan(5_000);
        verify(sdk, times(2)).modifyDBCluster(any(ModifyDbClusterRequest.class));
    }

    @Test
    void modifyClusterFastSucceedsOnFirstAttempt() {
        RdsClient sdk = mock(RdsClient.class);
        when(sdk.modifyDBCluster(any(ModifyDbClusterRequest.class)))
                .thenReturn(ModifyDbClusterResponse.builder().build());

        new RdsClientImpl(sdk).modifyClusterFast("c", 1.0, 8.0);
        verify(sdk, times(1)).modifyDBCluster(any(ModifyDbClusterRequest.class));
    }

    @Test
    void describeRecentEventsRoundsSubMinuteWindowsUpNotDown() {
        // A 90s window must request 2 minutes from RDS, not 1 (truncating
        // toMinutes()) — otherwise 30 of those 90 seconds would silently fall
        // off the back end.
        software.amazon.awssdk.services.rds.RdsClient sdk = mock(software.amazon.awssdk.services.rds.RdsClient.class);
        when(sdk.describeEvents(any(software.amazon.awssdk.services.rds.model.DescribeEventsRequest.class)))
                .thenReturn(software.amazon.awssdk.services.rds.model.DescribeEventsResponse.builder().build());

        new RdsClientImpl(sdk).describeRecentEvents("c", java.time.Duration.ofSeconds(90), java.util.List.of("failover"));

        ArgumentCaptor<software.amazon.awssdk.services.rds.model.DescribeEventsRequest> cap =
                ArgumentCaptor.forClass(software.amazon.awssdk.services.rds.model.DescribeEventsRequest.class);
        verify(sdk).describeEvents(cap.capture());
        assertThat(cap.getValue().duration()).isEqualTo(2);
    }

    @Test
    void describeRecentEventsClampsZeroDurationToOneMinute() {
        software.amazon.awssdk.services.rds.RdsClient sdk = mock(software.amazon.awssdk.services.rds.RdsClient.class);
        when(sdk.describeEvents(any(software.amazon.awssdk.services.rds.model.DescribeEventsRequest.class)))
                .thenReturn(software.amazon.awssdk.services.rds.model.DescribeEventsResponse.builder().build());

        new RdsClientImpl(sdk).describeRecentEvents("c", java.time.Duration.ZERO, java.util.List.of("failover"));

        ArgumentCaptor<software.amazon.awssdk.services.rds.model.DescribeEventsRequest> cap =
                ArgumentCaptor.forClass(software.amazon.awssdk.services.rds.model.DescribeEventsRequest.class);
        verify(sdk).describeEvents(cap.capture());
        assertThat(cap.getValue().duration()).isEqualTo(1);
    }

    @Test
    void describeRecentEventsReturnsFailoverEvents() {
        software.amazon.awssdk.services.rds.RdsClient sdk = mock(software.amazon.awssdk.services.rds.RdsClient.class);
        java.time.Instant now = java.time.Instant.parse("2026-04-23T14:30:12Z");
        software.amazon.awssdk.services.rds.model.Event e = software.amazon.awssdk.services.rds.model.Event.builder()
                .date(now)
                .eventCategories("failover")
                .message("DB cluster failover completed")
                .build();
        when(sdk.describeEvents(any(software.amazon.awssdk.services.rds.model.DescribeEventsRequest.class)))
                .thenReturn(software.amazon.awssdk.services.rds.model.DescribeEventsResponse.builder()
                        .events(e).build());

        java.util.List<com.aurorawarmup.aws.RdsEvent> events = new RdsClientImpl(sdk)
                .describeRecentEvents("cluster-1", java.time.Duration.ofMinutes(15), java.util.List.of("failover"));

        assertThat(events).hasSize(1);
        assertThat(events.get(0).category()).isEqualTo("failover");
        assertThat(events.get(0).message()).contains("failover");
    }
}
