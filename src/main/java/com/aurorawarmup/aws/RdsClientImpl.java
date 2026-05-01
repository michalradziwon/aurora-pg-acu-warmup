package com.aurorawarmup.aws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.rds.model.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

public class RdsClientImpl implements RdsClient {

    private static final Logger LOG = LoggerFactory.getLogger(RdsClientImpl.class);

    // Aurora modifyDBCluster is eventually-consistent: after a modify, the cluster
    // sits in `modifying` for a few seconds before returning to `available`. Concurrent
    // modifies in that window fail with InvalidDbClusterStateException. Retry with
    // exponential backoff, capped per-sleep at 60s so the long tail doesn't extend
    // beyond what's sensible for "wait until cluster is modifyable again". With 10
    // attempts, 5s initial, 60s cap, the nine sleeps are 5+10+20+40+60+60+60+60+60
    // = 375s ≈ 6m 15s wall-clock + 10 API round-trips before giving up.
    private static final int DEFAULT_MODIFY_MAX_ATTEMPTS = 10;
    private static final Duration DEFAULT_MODIFY_INITIAL_BACKOFF = Duration.ofSeconds(5);
    private static final Duration MODIFY_BACKOFF_CAP = Duration.ofSeconds(60);

    // Shutdown-fast budget: 2 attempts, 2s initial backoff -> at most ~2s wall
    // clock. Tight enough that Docker's default --stop-timeout=10 won't SIGKILL
    // mid-retry, loose enough to absorb the typical "available -> modifying"
    // race window if it happens at exit.
    private static final int FAST_MODIFY_MAX_ATTEMPTS = 2;
    private static final Duration FAST_MODIFY_INITIAL_BACKOFF = Duration.ofSeconds(2);

    private final software.amazon.awssdk.services.rds.RdsClient sdk;
    private final int modifyMaxAttempts;
    private final Duration modifyInitialBackoff;

    public RdsClientImpl(software.amazon.awssdk.services.rds.RdsClient sdk) {
        this(sdk, DEFAULT_MODIFY_MAX_ATTEMPTS, DEFAULT_MODIFY_INITIAL_BACKOFF);
    }

    /** Test-only constructor: short backoff to keep retry tests fast. */
    RdsClientImpl(software.amazon.awssdk.services.rds.RdsClient sdk, int maxAttempts, Duration initialBackoff) {
        this.sdk = sdk;
        this.modifyMaxAttempts = maxAttempts;
        this.modifyInitialBackoff = initialBackoff;
    }

    @Override
    public AcuConfig describeCluster(String clusterId) {
        DescribeDbClustersResponse resp = sdk.describeDBClusters(
                DescribeDbClustersRequest.builder().dbClusterIdentifier(clusterId).build());
        if (resp.dbClusters().isEmpty()) throw new IllegalStateException("No cluster: " + clusterId);
        ServerlessV2ScalingConfigurationInfo s = resp.dbClusters().get(0).serverlessV2ScalingConfiguration();
        return new AcuConfig(s.minCapacity(), s.maxCapacity());
    }

    @Override
    public String describeWriterInstanceId(String clusterId) {
        DescribeDbClustersResponse resp = sdk.describeDBClusters(
                DescribeDbClustersRequest.builder().dbClusterIdentifier(clusterId).build());
        if (resp.dbClusters().isEmpty()) return null;
        return resp.dbClusters().get(0).dbClusterMembers().stream()
                .filter(DBClusterMember::isClusterWriter)
                .map(DBClusterMember::dbInstanceIdentifier)
                .findFirst()
                .orElse(null);
    }

    @Override
    public String describeClusterStatus(String clusterId) {
        DescribeDbClustersResponse resp = sdk.describeDBClusters(
                DescribeDbClustersRequest.builder().dbClusterIdentifier(clusterId).build());
        if (resp.dbClusters().isEmpty()) throw new IllegalStateException("No cluster: " + clusterId);
        return resp.dbClusters().get(0).status();
    }

    @Override
    public void modifyCluster(String clusterId, double min, double max) {
        modifyClusterWithBudget(clusterId, min, max, modifyMaxAttempts, modifyInitialBackoff);
    }

    @Override
    public void modifyClusterFast(String clusterId, double min, double max) {
        modifyClusterWithBudget(clusterId, min, max, FAST_MODIFY_MAX_ATTEMPTS, FAST_MODIFY_INITIAL_BACKOFF);
    }

    private void modifyClusterWithBudget(String clusterId, double min, double max,
                                         int maxAttempts, Duration initialBackoff) {
        Duration backoff = initialBackoff;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            LOG.info("modifyCluster ATTEMPT {}/{}: cluster={} setting min={} max={}",
                    attempt, maxAttempts, clusterId, min, max);
            try {
                sdk.modifyDBCluster(ModifyDbClusterRequest.builder()
                        .dbClusterIdentifier(clusterId)
                        .serverlessV2ScalingConfiguration(
                                ServerlessV2ScalingConfiguration.builder().minCapacity(min).maxCapacity(max).build())
                        .applyImmediately(true)
                        .build());
                LOG.info("modifyCluster SUCCESS: cluster={} min={} max={} (attempt {}/{})",
                        clusterId, min, max, attempt, maxAttempts);
                return;
            } catch (InvalidDbClusterStateException e) {
                if (attempt == maxAttempts) {
                    LOG.error("modifyCluster GAVE UP after {}/{} attempts: cluster={} target=[{}..{}] last error: {}",
                            attempt, maxAttempts, clusterId, min, max, e.getMessage());
                    throw e;
                }
                LOG.warn("modifyCluster attempt {}/{} failed ({}); retrying in {}",
                        attempt, maxAttempts, e.getMessage(), backoff);
                try { Thread.sleep(backoff.toMillis()); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("modifyCluster retry interrupted", ie);
                }
                // Double + cap so the long tail doesn't stretch into 20+ minute
                // sleeps. 60s is plenty for a cluster that's just transitioning
                // through `modifying`; longer than that and there's something
                // structurally wrong worth surfacing as a hard failure.
                backoff = Duration.ofMillis(Math.min(
                        backoff.multipliedBy(2).toMillis(),
                        MODIFY_BACKOFF_CAP.toMillis()));
            }
        }
    }

    @Override
    public List<RdsEvent> describeRecentEvents(String clusterId, Duration window, List<String> categories) {
        // RDS DescribeEvents takes a duration in minutes. Round up so a 90s
        // window becomes 2 minutes (not silently truncated to 1).
        long minutes = Math.max(1, (window.getSeconds() + 59) / 60);
        DescribeEventsRequest req = DescribeEventsRequest.builder()
                .sourceIdentifier(clusterId)
                .sourceType(SourceType.DB_CLUSTER)
                .eventCategories(categories)
                .duration((int) minutes)
                .build();
        DescribeEventsResponse resp = sdk.describeEvents(req);
        List<RdsEvent> out = new ArrayList<>();
        for (Event e : resp.events()) {
            String category = e.eventCategories().isEmpty() ? "" : e.eventCategories().get(0);
            out.add(new RdsEvent(e.date(), category, e.message()));
        }
        return out;
    }
}
