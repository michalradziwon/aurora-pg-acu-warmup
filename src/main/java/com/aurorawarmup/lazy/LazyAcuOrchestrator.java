package com.aurorawarmup.lazy;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.AcuConvergencePoller;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.metrics.DbReading;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.function.Supplier;

/**
 * Drives the five-phase lazy-acu-adjustment state machine:
 * SNAPSHOT -> LAZY_FLOOR -> LAZY_WARMUP -> LAZY_DROP -> LAZY_SETTLE -> LAZY_RESTORE.
 *
 * Pure control-plane: only calls {@link RdsClient#modifyCluster} and reads
 * ACU from the supplied source. RESTORE always runs in {@code finally}.
 */
public final class LazyAcuOrchestrator {

    private static final Logger LOG = LoggerFactory.getLogger(LazyAcuOrchestrator.class);

    private final String clusterId;
    private final LazyAcuParams params;
    private final RdsClient rds;
    private final Supplier<OptionalDouble> acuReader;
    private final Clock clock;
    private final Duration pollInterval;
    private final Supplier<DbReading> dbReader;
    private final Supplier<AcuConfig> bandReader;
    private final Supplier<String> statusReader;

    public LazyAcuOrchestrator(String clusterId, LazyAcuParams params, RdsClient rds,
                               Supplier<OptionalDouble> acuReader, Clock clock,
                               Duration pollInterval) {
        this(clusterId, params, rds, acuReader, clock, pollInterval, () -> DbReading.empty(), null, null);
    }

    public LazyAcuOrchestrator(String clusterId, LazyAcuParams params, RdsClient rds,
                               Supplier<OptionalDouble> acuReader, Clock clock,
                               Duration pollInterval,
                               Supplier<DbReading> dbReader) {
        this(clusterId, params, rds, acuReader, clock, pollInterval, dbReader, null, null);
    }

    public LazyAcuOrchestrator(String clusterId, LazyAcuParams params, RdsClient rds,
                               Supplier<OptionalDouble> acuReader, Clock clock,
                               Duration pollInterval,
                               Supplier<DbReading> dbReader,
                               Supplier<AcuConfig> bandReader) {
        this(clusterId, params, rds, acuReader, clock, pollInterval, dbReader, bandReader, null);
    }

    public LazyAcuOrchestrator(String clusterId, LazyAcuParams params, RdsClient rds,
                               Supplier<OptionalDouble> acuReader, Clock clock,
                               Duration pollInterval,
                               Supplier<DbReading> dbReader,
                               Supplier<AcuConfig> bandReader,
                               Supplier<String> statusReader) {
        this.clusterId = clusterId;
        this.params = params;
        this.rds = rds;
        this.acuReader = acuReader;
        this.clock = clock;
        this.pollInterval = pollInterval;
        this.dbReader = dbReader == null ? (() -> DbReading.empty()) : dbReader;
        this.bandReader = bandReader;
        this.statusReader = statusReader;
    }

    public LazyAcuResult run() {
        List<LazyAcuResult.PhaseRow> phases = new ArrayList<>();
        AcuConfig original = rds.describeCluster(clusterId);
        LOG.info("lazy-acu-adjustment: snapshot original band cluster={} [{}..{}]",
                clusterId, original.min(), original.max());

        try {
            phases.add(safePhase(LazyPhase.LAZY_FLOOR,
                    () -> runConvergencePhase(LazyPhase.LAZY_FLOOR,
                            params.rangeMin(), params.rangeMin(), params.rangeMin())));
            phases.add(safePhase(LazyPhase.LAZY_WARMUP,
                    () -> runConvergencePhase(LazyPhase.LAZY_WARMUP,
                            params.warmed(), params.rangeMax(), params.warmed())));
            phases.add(safePhase(LazyPhase.LAZY_DROP,
                    () -> runConvergencePhase(LazyPhase.LAZY_DROP,
                            params.rangeMin(), params.dropMax(), params.rangeMin())));
            phases.add(safePhase(LazyPhase.LAZY_SETTLE, this::runSettlePhase));
        } finally {
            try {
                LOG.info("lazy-acu-adjustment: RESTORE cluster={} -> [{}..{}]",
                        clusterId, original.min(), original.max());
                rds.modifyCluster(clusterId, original.min(), original.max());
                phases.add(new LazyAcuResult.PhaseRow(LazyPhase.LAZY_RESTORE,
                        original.min(), original.max(), true, Duration.ZERO, null,
                        java.util.List.of(), java.util.List.of()));
            } catch (Exception e) {
                LOG.warn("lazy-acu-adjustment: RESTORE failed: {}", e.getMessage());
            }
        }

        return new LazyAcuResult(original, phases);
    }

    private AcuConfig liveBand() {
        if (bandReader == null) return null;
        try {
            return bandReader.get();
        } catch (Throwable t) {
            return null;
        }
    }

    static String formatDbContext(DbReading db) {
        return formatPollContext(Double.NaN, Double.NaN, db, null);
    }

    static String formatPollContext(double bandMin, double bandMax, DbReading db, String clusterStatus) {
        if (db == null) db = DbReading.empty();
        return String.format(
                "min_acu=%s max_acu=%s cluster_status=%s failover=0 db_conn=%s db_cpu_pct=%s db_freeable_memory_mb=%s db_load=%s",
                Double.isNaN(bandMin) ? "?" : String.format("%.2f", bandMin),
                Double.isNaN(bandMax) ? "?" : String.format("%.2f", bandMax),
                clusterStatus == null || clusterStatus.isEmpty() ? "?" : clusterStatus,
                db.dbConnections() == null ? "?" : String.valueOf(db.dbConnections()),
                db.dbCpuPct() == null ? "?" : String.format("%.0f", db.dbCpuPct()),
                db.dbFreeableMemoryMb() == null ? "?" : String.format("%.0f", db.dbFreeableMemoryMb()),
                db.dbLoadAvg() == null ? "?" : String.format("%.2f", db.dbLoadAvg()));
    }

    private LazyAcuResult.PhaseRow safePhase(LazyPhase phase, java.util.function.Supplier<LazyAcuResult.PhaseRow> body) {
        try {
            return body.get();
        } catch (Throwable t) {
            LOG.warn("lazy-acu-adjustment: {} threw {}: {} — recording NOT_CONVERGED and continuing",
                    phase, t.getClass().getSimpleName(), t.getMessage());
            return new LazyAcuResult.PhaseRow(phase, Double.NaN, Double.NaN, false,
                    Duration.ZERO, null, java.util.List.of(), java.util.List.of());
        }
    }

    private LazyAcuResult.PhaseRow runConvergencePhase(LazyPhase phase, double bandMin,
                                                       double bandMax, double target) {
        LOG.info("lazy-acu-adjustment: {} ATTEMPT cluster={} setting band [{}..{}] target={}",
                phase, clusterId, bandMin, bandMax, target);
        rds.modifyCluster(clusterId, bandMin, bandMax);
        LOG.info("lazy-acu-adjustment: {} band set; polling until ACU within ±{} of {}",
                phase, AcuConvergencePoller.TOLERANCE, target);
        AcuConvergencePoller poller = new AcuConvergencePoller(acuReader, clock, pollInterval);
        java.util.List<AcuConvergencePoller.Observation> obs = new java.util.ArrayList<>();
        java.util.List<LazyTrajectoryRow> trajectory = new java.util.ArrayList<>();
        AcuConvergencePoller.Result r = poller.pollUntilConverged(
                phase.name(), target, params.phaseTimeout(),
                o -> {
                    obs.add(o);
                    AcuConfig live = liveBand();
                    DbReading db = readDbSafely();
                    String status = readStatusSafely();
                    trajectory.add(new LazyTrajectoryRow(
                            o.timestamp(), o.acu(),
                            live == null ? bandMin : live.min(),
                            live == null ? bandMax : live.max(),
                            status, db));
                },
                () -> {
                    AcuConfig live = liveBand();
                    return formatPollContext(
                            live == null ? bandMin : live.min(),
                            live == null ? bandMax : live.max(),
                            dbReader.get(),
                            readStatusSafely());
                });
        return new LazyAcuResult.PhaseRow(phase, bandMin, bandMax, r.converged(),
                r.elapsed(), r.lastReading(), obs, trajectory);
    }

    private LazyAcuResult.PhaseRow runSettlePhase() {
        double bandMin = params.rangeMin();
        double bandMax = params.rangeMax();
        LOG.info("lazy-acu-adjustment: {} ATTEMPT cluster={} setting band [{}..{}]; observing for {}",
                LazyPhase.LAZY_SETTLE, clusterId, bandMin, bandMax, params.settleDuration());
        rds.modifyCluster(clusterId, bandMin, bandMax);
        Instant start = clock.instant();
        Double last = null;
        java.util.List<AcuConvergencePoller.Observation> obsList = new java.util.ArrayList<>();
        java.util.List<LazyTrajectoryRow> trajectory = new java.util.ArrayList<>();
        while (Duration.between(start, clock.instant()).compareTo(params.settleDuration()) < 0) {
            OptionalDouble r = acuReader.get();
            long elapsedSec = Duration.between(start, clock.instant()).toSeconds();
            AcuConfig live = liveBand();
            DbReading db = readDbSafely();
            String status = readStatusSafely();
            double effMin = live == null ? bandMin : live.min();
            double effMax = live == null ? bandMax : live.max();
            String extra = formatPollContext(effMin, effMax, db, status);
            Instant ts = clock.instant();
            if (r.isPresent()) {
                last = r.getAsDouble();
                obsList.add(new AcuConvergencePoller.Observation(ts, last));
                trajectory.add(new LazyTrajectoryRow(ts, last, effMin, effMax, status, db));
                LOG.info("lazy-acu-adjustment: {} observing acu={} elapsed={}s/{}s {}",
                        LazyPhase.LAZY_SETTLE, last, elapsedSec, params.settleDuration().toSeconds(),
                        extra);
            } else {
                trajectory.add(new LazyTrajectoryRow(ts, null, effMin, effMax, status, db));
                LOG.info("lazy-acu-adjustment: {} observing acu=<no-data> elapsed={}s/{}s {}",
                        LazyPhase.LAZY_SETTLE, elapsedSec, params.settleDuration().toSeconds(),
                        extra);
            }
            if (pollInterval.toMillis() > 0) {
                try { Thread.sleep(pollInterval.toMillis()); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    LOG.info("lazy-acu-adjustment: SETTLE interrupted at {}s",
                            Duration.between(start, clock.instant()).toSeconds());
                    break;
                }
            }
        }
        Duration elapsed = Duration.between(start, clock.instant());
        LOG.info("lazy-acu-adjustment: {} done after {}s final_acu={}",
                LazyPhase.LAZY_SETTLE, elapsed.toSeconds(), last);
        return new LazyAcuResult.PhaseRow(LazyPhase.LAZY_SETTLE, bandMin, bandMax, true,
                elapsed, last, obsList, trajectory);
    }

    private DbReading readDbSafely() {
        try { return dbReader.get(); }
        catch (Throwable t) { return DbReading.empty(); }
    }

    private String readStatusSafely() {
        if (statusReader == null) return null;
        try { return statusReader.get(); }
        catch (Throwable t) { return null; }
    }
}
