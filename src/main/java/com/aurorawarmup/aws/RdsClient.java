package com.aurorawarmup.aws;

import java.time.Duration;
import java.util.List;

public interface RdsClient {
    AcuConfig describeCluster(String clusterId);

    /**
     * Returns the cluster's current {@code Status} field — typically
     * {@code "available"}, {@code "modifying"}, {@code "starting"},
     * {@code "stopping"}, etc. Surfaced so a background monitor can log when
     * the cluster transitions into {@code "modifying"} (which blocks our own
     * {@link #modifyCluster} calls until it returns to {@code "available"}).
     */
    String describeClusterStatus(String clusterId);

    void modifyCluster(String clusterId, double min, double max);

    /**
     * Same as {@link #modifyCluster} but with a small retry budget (≈2 attempts,
     * 2s initial backoff). For the shutdown-hook {@code restoreBand} path:
     * Docker's default {@code --stop-timeout=10} would SIGKILL the JVM long
     * before the 5+ minute standard retry budget elapses, so we'd rather give
     * up fast than block exit.
     */
    void modifyClusterFast(String clusterId, double min, double max);

    /** Returns events from the given window for the given cluster, filtered by categories (e.g. "failover"). */
    List<RdsEvent> describeRecentEvents(String clusterId, Duration window, List<String> categories);

    /**
     * Returns the {@code DBInstanceIdentifier} of the cluster's writer member
     * (the {@code IsClusterWriter == true} entry in {@code DBClusterMembers}).
     * Used to query Performance Insights metrics ({@code DBLoad},
     * {@code ActiveTransactions}) with the per-instance dimension, since AWS
     * does not publish them at the cluster level.
     *
     * <p>Returns {@code null} if no writer is currently visible (transient
     * during failover, or if the cluster has no instances). Default
     * implementation returns {@code null} so existing test mocks compile
     * unchanged — the dependent feature (per-instance PI metric query) just
     * silently falls back to cluster-dimension querying when the writer can't
     * be resolved.</p>
     */
    default String describeWriterInstanceId(String clusterId) {
        return null;
    }
}
