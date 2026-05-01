package com.aurorawarmup.prep;

import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.aws.RdsEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Polls RDS describeEvents periodically looking for failover events on a cluster.
 * Thread-safe: callers read {@link #isFailoverDetected()} from any thread.
 */
public class FailoverMonitor {

    private static final Logger LOG = LoggerFactory.getLogger(FailoverMonitor.class);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(30);
    private static final Duration LOOKBACK = Duration.ofMinutes(15);

    private final RdsClient rds;
    private final String clusterId;
    private final Runnable onDetection;
    private final AtomicBoolean detected = new AtomicBoolean(false);
    private ScheduledExecutorService exec;

    public FailoverMonitor(RdsClient rds, String clusterId, Runnable onDetection) {
        this.rds = rds;
        this.clusterId = clusterId;
        this.onDetection = onDetection;
    }

    public void start() {
        exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "failover-monitor");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleAtFixedRate(this::pollSafe,
                POLL_INTERVAL.toSeconds(), POLL_INTERVAL.toSeconds(), TimeUnit.SECONDS);
    }

    public boolean isFailoverDetected() { return detected.get(); }

    public void stop() {
        if (exec != null) exec.shutdownNow();
    }

    private void pollSafe() {
        try {
            if (detected.get()) return;
            List<RdsEvent> events = rds.describeRecentEvents(clusterId, LOOKBACK, List.of("failover"));
            if (!events.isEmpty()) {
                RdsEvent e = events.get(events.size() - 1);
                LOG.warn("FAILOVER DETECTED: {} at {} ({})", e.message(), e.timestamp(), e.category());
                detected.set(true);
                if (onDetection != null) {
                    try { onDetection.run(); } catch (Exception ex) {
                        LOG.warn("onDetection callback failed: {}", ex.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            LOG.debug("failover poll failed: {}", e.getMessage());
        }
    }
}
