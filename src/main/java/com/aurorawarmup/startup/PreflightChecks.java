package com.aurorawarmup.startup;

import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.session.ConnectionSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.OptionalDouble;

/**
 * Fast-fail checks before a run starts so the operator gets a clear error rather
 * than discovering misconfiguration mid-warmup. Three probes:
 *
 * <ol>
 *   <li>JDBC: open a connection through the wrapper, run {@code SELECT 1}.
 *       The wrapper's first connect does cluster topology discovery, which can
 *       take a couple seconds against a real Aurora endpoint — caller should
 *       allow ~15s.</li>
 *   <li>RDS: describe the cluster and log the current Min/Max scaling band.</li>
 *   <li>CloudWatch: read the latest ACU datapoint. Empty result is logged but
 *       not fatal — it's normal for a freshly-paused cluster.</li>
 * </ol>
 */
public class PreflightChecks {

    private static final Logger LOG = LoggerFactory.getLogger(PreflightChecks.class);

    private final ConnectionSupplier connFactory;
    private final RdsClient rds;
    private final CloudWatchSampler cw;

    public PreflightChecks(ConnectionSupplier connFactory, RdsClient rds, CloudWatchSampler cw) {
        this.connFactory = connFactory;
        this.rds = rds;
        this.cw = cw;
    }

    public void run(String clusterId) {
        try (Connection c = connFactory.get();
             PreparedStatement ps = c.prepareStatement("SELECT 1");
             ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                throw new IllegalStateException("Preflight: JDBC SELECT 1 returned no row");
            }
            LOG.info("preflight: JDBC reachable, SELECT 1 succeeded");
        } catch (SQLException e) {
            throw new IllegalStateException("Preflight: JDBC connection failed: " + e.getMessage(), e);
        }

        var acu = rds.describeCluster(clusterId);
        LOG.info("preflight: RDS cluster={} scaling=[{}..{}]", clusterId, acu.min(), acu.max());

        OptionalDouble latest = cw.latestAcu(clusterId);
        LOG.info("preflight: CloudWatch latest_acu={}",
                latest.isPresent() ? latest.getAsDouble() : "<none>");
    }
}
