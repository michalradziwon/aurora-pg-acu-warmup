package com.aurorawarmup.session;

import com.aurorawarmup.config.ConfigException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit-level coverage for {@link JdbcPool} — focuses on configuration handling
 * (URL prefix validation, wrapper plugin props mapping). The actual
 * borrow/return + resize behavior is exercised end-to-end against a real
 * Postgres in {@code SessionPoolResizeIT}.
 */
class JdbcPoolTest {

    @Test
    void rejectsBlankJdbcUrl() {
        assertThatThrownBy(() -> JdbcPool.builder()
                .jdbcUrl(null).user("u").password("p")
                .plugins(WrapperPluginConfig.empty())
                .initialSize(1)
                .build())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("--jdbc-url");
    }

    @Test
    void rejectsNonPositiveInitialSize() {
        assertThatThrownBy(() -> JdbcPool.builder()
                .jdbcUrl("jdbc:aws-wrapper:postgresql://h/db")
                .user("u").password("p")
                .plugins(WrapperPluginConfig.empty())
                .initialSize(0)
                .build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("initialSize");
    }

    @Test
    void rewritesPlainPgjdbcUrl() {
        // The pool delegates URL normalization to ConnectionFactory's logic so
        // the user can paste the AWS console URL straight in.
        JdbcPool p = JdbcPool.builder()
                .jdbcUrl("jdbc:postgresql://h:5432/db")
                .user("u").password("p")
                .plugins(WrapperPluginConfig.empty())
                .initialSize(1)
                .skipJdbcUrlRewrite(true)   // suppress WARN in test
                .buildLazy();               // no actual JDBC connection
        assertThat(p.effectiveJdbcUrl()).isEqualTo("jdbc:aws-wrapper:postgresql://h:5432/db");
    }

    @Test
    void wrapperPluginsArePropagatedToProperties() {
        JdbcPool p = JdbcPool.builder()
                .jdbcUrl("jdbc:aws-wrapper:postgresql://h/db")
                .user("u").password("p")
                .plugins(WrapperPluginConfig.auroraDefaults().withProp("iamRegion", "us-west-2"))
                .initialSize(1)
                .buildLazy();
        assertThat(p.dataSourceProperties().getProperty("wrapperPlugins")).isEqualTo("failover2,efm2");
        assertThat(p.dataSourceProperties().getProperty("iamRegion")).isEqualTo("us-west-2");
        assertThat(p.dataSourceProperties().getProperty("user")).isEqualTo("u");
    }

    @Test
    void unsupportedJdbcUrlIsRejected() {
        assertThatThrownBy(() -> JdbcPool.builder()
                .jdbcUrl("jdbc:mysql://h/db")
                .user("u").password("p")
                .plugins(WrapperPluginConfig.empty())
                .initialSize(1)
                .buildLazy())
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("Unsupported JDBC URL");
    }
}
