package com.aurorawarmup.session;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aurorawarmup.config.ConfigException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class ConnectionFactoryTest {

    private ListAppender<ILoggingEvent> appender;
    private Logger factoryLogger;

    @BeforeEach
    void attachAppender() {
        factoryLogger = (Logger) LoggerFactory.getLogger(ConnectionFactory.class);
        appender = new ListAppender<>();
        appender.start();
        factoryLogger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        factoryLogger.detachAppender(appender);
    }

    @Test
    void wrapperUrlIsAcceptedAsIs() {
        ConnectionFactory f = new ConnectionFactory(
                "jdbc:aws-wrapper:postgresql://h:5432/db", "u", "p",
                WrapperPluginConfig.auroraDefaults(), new RecordingConnector());
        assertThat(f.effectiveUrl()).isEqualTo("jdbc:aws-wrapper:postgresql://h:5432/db");
    }

    @Test
    void plainPgjdbcUrlIsRewrittenToWrapperUrl() {
        ConnectionFactory f = new ConnectionFactory(
                "jdbc:postgresql://h:5432/db", "u", "p",
                WrapperPluginConfig.empty(), new RecordingConnector());
        assertThat(f.effectiveUrl()).isEqualTo("jdbc:aws-wrapper:postgresql://h:5432/db");
    }

    @Test
    void unsupportedUrlIsRejected() {
        assertThatThrownBy(() -> new ConnectionFactory(
                "jdbc:mysql://h/db", "u", "p", WrapperPluginConfig.empty(), new RecordingConnector()))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("jdbc:mysql");
    }

    @Test
    void blankUrlIsRejected() {
        assertThatThrownBy(() -> new ConnectionFactory(
                "  ", "u", "p", WrapperPluginConfig.empty(), new RecordingConnector()))
                .isInstanceOf(ConfigException.class);
        assertThatThrownBy(() -> new ConnectionFactory(
                null, "u", "p", WrapperPluginConfig.empty(), new RecordingConnector()))
                .isInstanceOf(ConfigException.class);
    }

    @Test
    void propertiesIncludeUserPasswordAndWrapperPlugins() {
        ConnectionFactory f = new ConnectionFactory(
                "jdbc:aws-wrapper:postgresql://h/db", "alice", "s3cret",
                WrapperPluginConfig.auroraDefaults(), new RecordingConnector());
        Properties p = f.propertiesCopy();
        assertThat(p.getProperty("user")).isEqualTo("alice");
        assertThat(p.getProperty("password")).isEqualTo("s3cret");
        assertThat(p.getProperty("wrapperPlugins")).isEqualTo("failover2,efm2");
    }

    @Test
    void extraPropsFromPluginConfigPropagate() {
        ConnectionFactory f = new ConnectionFactory(
                "jdbc:aws-wrapper:postgresql://h/db", "u", "p",
                WrapperPluginConfig.auroraDefaults().withProp("iamRegion", "us-west-2"),
                new RecordingConnector());
        assertThat(f.propertiesCopy().getProperty("iamRegion")).isEqualTo("us-west-2");
    }

    @Test
    void getCallsUnderlyingConnectorWithEffectiveUrlAndProps() throws SQLException {
        RecordingConnector rc = new RecordingConnector();
        ConnectionFactory f = new ConnectionFactory(
                "jdbc:postgresql://h/db", "u", "p", WrapperPluginConfig.empty(), rc);
        Connection got = f.get();
        assertThat(got).isSameAs(rc.returnedConnection);
        assertThat(rc.calls).hasSize(1);
        assertThat(rc.calls.get(0).url).isEqualTo("jdbc:aws-wrapper:postgresql://h/db");
        assertThat(rc.calls.get(0).props.getProperty("user")).isEqualTo("u");
    }

    @Test
    void plainPgjdbcUrlEmitsRewriteWarnByDefault() {
        new ConnectionFactory(
                "jdbc:postgresql://h:5432/db", "u", "p",
                WrapperPluginConfig.empty(), new RecordingConnector());
        assertThat(appender.list)
                .filteredOn(e -> e.getLevel() == Level.WARN)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(m -> m.contains("Rewriting plain"));
    }

    @Test
    void skipUrlRewriteSuppressesWarnButStillRewrites() {
        ConnectionFactory f = new ConnectionFactory(
                "jdbc:postgresql://h:5432/db", "u", "p",
                WrapperPluginConfig.empty(), new RecordingConnector(), true);
        assertThat(f.effectiveUrl()).isEqualTo("jdbc:aws-wrapper:postgresql://h:5432/db");
        assertThat(appender.list)
                .filteredOn(e -> e.getLevel() == Level.WARN)
                .as("WARN should be suppressed when skipUrlRewrite=true")
                .isEmpty();
    }

    @Test
    void skipUrlRewriteWithWrapperUrlIsNoOp() {
        ConnectionFactory f = new ConnectionFactory(
                "jdbc:aws-wrapper:postgresql://h/db", "u", "p",
                WrapperPluginConfig.empty(), new RecordingConnector(), true);
        assertThat(f.effectiveUrl()).isEqualTo("jdbc:aws-wrapper:postgresql://h/db");
        assertThat(appender.list).isEmpty();
    }

    private static class RecordingConnector implements JdbcConnector {
        final Connection returnedConnection = mock(Connection.class);
        final List<Call> calls = new ArrayList<>();
        @Override
        public Connection connect(String url, Properties props) {
            Properties copy = new Properties(); copy.putAll(props);
            calls.add(new Call(url, copy));
            return returnedConnection;
        }
        record Call(String url, Properties props) {}
    }
}
