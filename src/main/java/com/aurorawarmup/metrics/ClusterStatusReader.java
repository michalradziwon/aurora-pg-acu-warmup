package com.aurorawarmup.metrics;

import com.aurorawarmup.aws.RdsClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Wraps {@link RdsClient#describeClusterStatus(String)} with a tiny TTL cache so
 * the per-second {@link MetricsCollector} doesn't pound the RDS control-plane
 * API. Errors are swallowed: a transient AWS hiccup returns the last-known
 * value (or null on cold start) rather than propagating.
 */
public final class ClusterStatusReader {

    private static final Logger LOG = LoggerFactory.getLogger(ClusterStatusReader.class);

    private final RdsClient rds;
    private final String clusterId;
    private final Duration ttl;
    private final Clock clock;

    private volatile String cached = null;
    private volatile Instant cachedAt = Instant.EPOCH;

    public ClusterStatusReader(RdsClient rds, String clusterId, Duration ttl, Clock clock) {
        this.rds = rds;
        this.clusterId = clusterId;
        this.ttl = ttl;
        this.clock = clock;
    }

    public ClusterStatusReader(RdsClient rds, String clusterId) {
        this(rds, clusterId, Duration.ofSeconds(3), Clock.systemUTC());
    }

    public String read() {
        Instant now = clock.instant();
        if (cached != null && Duration.between(cachedAt, now).compareTo(ttl) < 0) {
            return cached;
        }
        try {
            String fresh = rds.describeClusterStatus(clusterId);
            cached = fresh;
            cachedAt = now;
            return fresh;
        } catch (Throwable t) {
            LOG.debug("describeClusterStatus failed for {}: {}: {}",
                    clusterId, t.getClass().getSimpleName(), t.getMessage());
            // Keep last-known-good value rather than null-ing it out.
            return cached;
        }
    }
}
