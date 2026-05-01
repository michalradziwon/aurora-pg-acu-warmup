package com.aurorawarmup.it;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.CloudWatchSampler;
import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.session.ConnectionFactory;
import com.aurorawarmup.session.WrapperPluginConfig;
import com.aurorawarmup.startup.PreflightChecks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * IT for {@link PreflightChecks} against a real Testcontainers PG. The wrapper
 * actually opens a connection and executes {@code SELECT 1}; RDS + CloudWatch
 * are still mocked since we don't need real AWS for preflight semantics.
 */
class PreflightChecksIT {

    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("warmup")
            .withUsername("warmup")
            .withPassword("warmup");

    static ConnectionFactory FACTORY;

    @BeforeAll
    static void start() {
        PG.start();
        FACTORY = new ConnectionFactory(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword(),
                WrapperPluginConfig.empty());
    }

    @AfterAll
    static void stop() { PG.stop(); }

    @Test
    void allChecksPassWithRealPgAndMockedAws() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeCluster(anyString())).thenReturn(new AcuConfig(0.5, 16.0));
        CloudWatchSampler cw = mock(CloudWatchSampler.class);
        when(cw.latestAcu(anyString())).thenReturn(OptionalDouble.of(2.0));

        assertThatCode(() -> new PreflightChecks(FACTORY, rds, cw).run("test-cluster"))
                .doesNotThrowAnyException();
    }

    @Test
    void surfacesJdbcFailureWhenPgUnreachable() {
        ConnectionFactory bad = new ConnectionFactory(
                "jdbc:postgresql://127.0.0.1:1/nope", "u", "p",
                WrapperPluginConfig.empty());
        RdsClient rds = mock(RdsClient.class);
        CloudWatchSampler cw = mock(CloudWatchSampler.class);
        assertThatThrownBy(() -> new PreflightChecks(bad, rds, cw).run("test-cluster"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JDBC");
    }
}
