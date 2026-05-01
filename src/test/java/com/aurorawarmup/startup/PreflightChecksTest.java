package com.aurorawarmup.startup;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.session.ConnectionSupplier;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PreflightChecksTest {

    @Test
    void allThreeChecksSucceed() throws Exception {
        ConnectionSupplier conn = stubConnection();
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(anyString())).thenReturn(new AcuConfig(1.0, 16.0));
        CloudWatchSampler cw = mock(CloudWatchSampler.class);
        when(cw.latestAcu(anyString())).thenReturn(OptionalDouble.of(2.5));

        assertThatCode(() -> new PreflightChecks(conn, rds, cw).run("c-1"))
                .doesNotThrowAnyException();
    }

    @Test
    void jdbcFailureSurfacesAsConnectivityError() throws Exception {
        ConnectionSupplier conn = () -> { throw new SQLException("connection refused"); };
        RdsClient rds = mock(RdsClient.class);
        CloudWatchSampler cw = mock(CloudWatchSampler.class);

        assertThatThrownBy(() -> new PreflightChecks(conn, rds, cw).run("c-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JDBC")
                .hasMessageContaining("connection refused");
    }

    @Test
    void rdsFailureSurfacesClearError() throws Exception {
        ConnectionSupplier conn = stubConnection();
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(anyString())).thenThrow(new IllegalStateException("No cluster: c-1"));
        CloudWatchSampler cw = mock(CloudWatchSampler.class);

        assertThatThrownBy(() -> new PreflightChecks(conn, rds, cw).run("c-1"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cloudwatchEmptyDoesNotFailButIsLogged() throws Exception {
        ConnectionSupplier conn = stubConnection();
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(anyString())).thenReturn(new AcuConfig(1.0, 16.0));
        CloudWatchSampler cw = mock(CloudWatchSampler.class);
        when(cw.latestAcu(anyString())).thenReturn(OptionalDouble.empty());

        assertThatCode(() -> new PreflightChecks(conn, rds, cw).run("c-1"))
                .doesNotThrowAnyException();
    }

    private static ConnectionSupplier stubConnection() throws SQLException {
        Connection c = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(c.prepareStatement(any(String.class))).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        return () -> c;
    }
}
