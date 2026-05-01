package com.aurorawarmup.config;

import com.aurorawarmup.warmup.WarmupParams;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunConfigTest {

    @Test
    void valid() {
        assertThatCode(() -> baseBuilder().build()).doesNotThrowAnyException();
    }

    @Test
    void rejectsBlankJdbcUrl() {
        assertThatThrownBy(() -> baseBuilder().jdbcUrl(null).build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--jdbc-url");
        assertThatThrownBy(() -> baseBuilder().jdbcUrl("").build())
                .isInstanceOf(ConfigException.class);
    }

    @Test
    void rejectsBlankJdbcUser() {
        assertThatThrownBy(() -> baseBuilder().jdbcUser(null).build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--jdbc-user");
    }

    @Test
    void rejectsBlankClusterId() {
        assertThatThrownBy(() -> baseBuilder().clusterId(null).build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--rds-cluster-id");
    }

    @Test
    void rejectsAcuMinNotPositive() {
        assertThatThrownBy(() -> baseBuilder().acuMin(0).build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--acu-min");
    }

    @Test
    void rejectsAcuMaxLessThanMin() {
        assertThatThrownBy(() -> baseBuilder().acuMin(8).acuMax(4).build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--acu-max");
    }

    @Test
    void rejectsBothSqlSourcesProvided() {
        assertThatThrownBy(() -> baseBuilder().sqlInline("SELECT 1").sqlFile(Path.of("q.sql")).build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("mutually exclusive");
    }

    @Test
    void rejectsNeitherSqlSourceProvided() {
        assertThatThrownBy(() -> baseBuilder().sqlInline(null).sqlFile(null).build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--sql-file or --sql-inline");
    }

    private static RunConfig.Builder baseBuilder() {
        return RunConfig.builder()
                .jdbcUrl("jdbc:aws-wrapper:postgresql://h:5432/db")
                .jdbcUser("u").jdbcPass("p")
                .wrapperPluginsCsv("failover2,efm2")
                .wrapperProps(Map.of())
                .unsafeJdbcDriver(false)
                .clusterId("cluster-1").awsRegion("us-west-2")
                .acuMin(1.0).acuMax(8.0)
                .sqlInline("SELECT 1").sqlFile(null).unsafeWrite(false)
                .warmupParams(WarmupParams.defaults())
                .outputDir(Path.of("./results")).runLabel(null)
                .metricsPort(0);
    }
}
