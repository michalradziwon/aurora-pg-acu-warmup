package com.aurorawarmup.prep;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.AcuConvergencePoller;
import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.function.Consumer;

public class AcuPreparer {

    private static final Logger LOG = LoggerFactory.getLogger(AcuPreparer.class);

    private final RdsClient rds;
    private final CloudWatchSampler cw;
    private final Duration pollInterval;
    private final Clock clock;

    public AcuPreparer(RdsClient rds, CloudWatchSampler cw, Duration pollInterval, Clock clock) {
        this.rds = rds;
        this.cw = cw;
        this.pollInterval = pollInterval;
        this.clock = clock;
    }

    public AcuConfig applyConfiguredBand(String clusterId, double configMin, double configMax) {
        LOG.info("apply-band: ATTEMPT cluster={} setting min={} max={}", clusterId, configMin, configMax);
        AcuConfig original = rds.describeCluster(clusterId);
        if (original.min() == configMin && original.max() == configMax) {
            LOG.info("apply-band: SKIP cluster={} already at [{}..{}]; original captured for restore",
                    clusterId, configMin, configMax);
            return original;
        }
        LOG.info("apply-band: cluster={} was=[{}..{}] -> setting [{}..{}]",
                clusterId, original.min(), original.max(), configMin, configMax);
        rds.modifyCluster(clusterId, configMin, configMax);
        LOG.info("apply-band: DONE cluster={} new=[{}..{}] original=[{}..{}]",
                clusterId, configMin, configMax, original.min(), original.max());
        return original;
    }

    public void restoreBand(String clusterId, AcuConfig original) {
        LOG.info("restore-band: ATTEMPT cluster={} setting min={} max={}",
                clusterId, original.min(), original.max());
        rds.modifyCluster(clusterId, original.min(), original.max());
        LOG.info("restore-band: DONE cluster={} restored to [{}..{}]",
                clusterId, original.min(), original.max());
    }

    /**
     * Same as {@link #restoreBand} but with the small retry budget appropriate
     * for shutdown hooks. Use only from a SIGTERM/SIGINT path where the JVM
     * may be SIGKILL'd at any moment (e.g., Docker's {@code --stop-timeout}).
     */
    public void restoreBandFast(String clusterId, AcuConfig original) {
        LOG.info("restore-band (fast): ATTEMPT cluster={} setting min={} max={}",
                clusterId, original.min(), original.max());
        rds.modifyClusterFast(clusterId, original.min(), original.max());
        LOG.info("restore-band (fast): DONE cluster={} restored to [{}..{}]",
                clusterId, original.min(), original.max());
    }

    public boolean cooldown(String clusterId, double targetAcu, Duration timeout, Consumer<AcuTrajectoryRow> sink) {
        return cooldown(clusterId, targetAcu, timeout, null, "cooldown", sink);
    }

    public boolean cooldown(String clusterId, double targetAcu, Duration timeout,
                            AcuConfig restoreTo, Consumer<AcuTrajectoryRow> sink) {
        return cooldown(clusterId, targetAcu, timeout, restoreTo, "cooldown", sink);
    }

    /**
     * Pin the cluster at {@code targetAcu} (min == max) and poll CW until the
     * observed ACU converges (delegated to {@link AcuConvergencePoller}, which
     * owns the tolerance and required-consecutive-samples policy). On exit,
     * restore the band to {@code restoreTo} (or the originally-observed band
     * if null).
     *
     * <p>{@code phaseLabel} controls the {@code phase=...} prefix on log lines
     * — pass {@code "PREP_PRE_COOLDOWN"} when called for the pre-warmup
     * convergence and {@code "COOLDOWN"} for the post-search-down phase, so
     * the logs aren't ambiguous.</p>
     */
    public boolean cooldown(String clusterId, double targetAcu, Duration timeout,
                            AcuConfig restoreTo, String phaseLabel,
                            Consumer<AcuTrajectoryRow> sink) {
        AcuConfig observed = rds.describeCluster(clusterId);
        AcuConfig restoreTarget = restoreTo != null ? restoreTo : observed;
        LOG.info("phase={} started: pinning cluster={} at min=max={} observed=[{}..{}] restoreTo=[{}..{}] timeout={}",
                phaseLabel, clusterId, targetAcu,
                observed.min(), observed.max(),
                restoreTarget.min(), restoreTarget.max(), timeout);
        rds.modifyCluster(clusterId, targetAcu, targetAcu);
        LOG.info("phase={} pinned cluster={} at min=max={}; polling until convergence",
                phaseLabel, clusterId, targetAcu);
        try {
            return poll(clusterId, targetAcu, timeout, phaseLabel, targetAcu, targetAcu, sink);
        } finally {
            LOG.info("phase={} restoring cluster={} band to [{}..{}]",
                    phaseLabel, clusterId, restoreTarget.min(), restoreTarget.max());
            rds.modifyCluster(clusterId, restoreTarget.min(), restoreTarget.max());
            LOG.info("phase={} restored cluster={} min={} max={}",
                    phaseLabel, clusterId, restoreTarget.min(), restoreTarget.max());
        }
    }

    public boolean warmup(String clusterId, double targetAcu, Duration timeout, boolean restoreMinAfter,
                          Consumer<AcuTrajectoryRow> sink) {
        AcuConfig original = rds.describeCluster(clusterId);
        LOG.info("phase=warmup started target={} original=[{}..{}]", targetAcu, original.min(), original.max());
        rds.modifyCluster(clusterId, targetAcu, original.max());
        try {
            return poll(clusterId, targetAcu, timeout, "warmup", targetAcu, original.max(), sink);
        } finally {
            if (restoreMinAfter) {
                rds.modifyCluster(clusterId, original.min(), original.max());
                LOG.info("phase=warmup restored min={} max={}", original.min(), original.max());
            }
        }
    }

    private boolean poll(String clusterId, double target, Duration timeout, String phase,
                         double configMin, double configMax, Consumer<AcuTrajectoryRow> sink) {
        AcuConvergencePoller poller = new AcuConvergencePoller(
                () -> cw.latestAcu(clusterId), clock, pollInterval);
        AcuConvergencePoller.Result r = poller.pollUntilConverged(phase, target, timeout, obs ->
                sink.accept(new AcuTrajectoryRow(obs.timestamp(), phase, obs.acu(), configMin, configMax)));
        return r.converged();
    }
}
