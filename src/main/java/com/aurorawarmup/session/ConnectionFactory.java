package com.aurorawarmup.session;

import com.aurorawarmup.config.ConfigException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

/**
 * Builds JDBC connections through the AWS Advanced JDBC Wrapper.
 *
 * <p>Validates the URL prefix at construction (must start with
 * {@code jdbc:aws-wrapper:postgresql://}). A plain {@code jdbc:postgresql://}
 * URL is rewritten with a WARN — convenient when copying URLs from the AWS
 * console. Other JDBC subprotocols are rejected.</p>
 *
 * <p>Loads both wrapper and pgjdbc {@link Class#forName(String)} eagerly so
 * jlink-stripped runtimes that drop {@code ServiceLoader} entries still find
 * the drivers.</p>
 */
public final class ConnectionFactory implements ConnectionSupplier {

    private static final Logger LOG = LoggerFactory.getLogger(ConnectionFactory.class);

    private static final String WRAPPER_PREFIX = "jdbc:aws-wrapper:";
    private static final String PG_PREFIX = "jdbc:postgresql:";
    private static final String WRAPPER_DRIVER = "software.amazon.jdbc.Driver";
    private static final String PG_DRIVER = "org.postgresql.Driver";

    private final String effectiveUrl;
    private final Properties baseProps;
    private final JdbcConnector connector;

    public ConnectionFactory(String jdbcUrl, String user, String pass, WrapperPluginConfig plugins) {
        this(jdbcUrl, user, pass, plugins, new JdbcConnector.DefaultJdbcConnector(), false);
    }

    public ConnectionFactory(String jdbcUrl, String user, String pass,
                             WrapperPluginConfig plugins, JdbcConnector connector) {
        this(jdbcUrl, user, pass, plugins, connector, false);
    }

    public ConnectionFactory(String jdbcUrl, String user, String pass,
                             WrapperPluginConfig plugins, JdbcConnector connector,
                             boolean skipUrlRewrite) {
        loadDriver(WRAPPER_DRIVER);
        loadDriver(PG_DRIVER);
        this.effectiveUrl = normalizeUrl(jdbcUrl, skipUrlRewrite);
        this.baseProps = buildProps(user, pass, plugins);
        this.connector = connector;
    }

    @Override
    public Connection get() throws SQLException {
        return connector.connect(effectiveUrl, baseProps);
    }

    public String effectiveUrl() { return effectiveUrl; }

    public Properties propertiesCopy() {
        Properties p = new Properties();
        p.putAll(baseProps);
        return p;
    }

    private static String normalizeUrl(String url, boolean skipRewrite) {
        if (url == null || url.isBlank()) throw new ConfigException("--jdbc-url is required");
        if (url.startsWith(WRAPPER_PREFIX)) return url;
        if (url.startsWith(PG_PREFIX)) {
            String rewritten = WRAPPER_PREFIX + url.substring("jdbc:".length());
            if (!skipRewrite) {
                LOG.warn("Rewriting plain {} URL to AWS-wrapper URL: {} -> {}", PG_PREFIX, url, rewritten);
            }
            return rewritten;
        }
        throw new ConfigException(
                "Unsupported JDBC URL: " + url + " (expected " + WRAPPER_PREFIX + "postgresql:// or " + PG_PREFIX + "//)");
    }

    private static Properties buildProps(String user, String pass, WrapperPluginConfig plugins) {
        Properties p = new Properties();
        if (user != null) p.setProperty("user", user);
        if (pass != null) p.setProperty("password", pass);
        p.setProperty("wrapperPlugins", plugins.pluginsAsCsv());
        for (Map.Entry<String, String> e : plugins.extraProps().entrySet()) {
            p.setProperty(e.getKey(), e.getValue());
        }
        return p;
    }

    private static void loadDriver(String className) {
        try { Class.forName(className); }
        catch (ClassNotFoundException e) {
            throw new IllegalStateException("JDBC driver missing on classpath: " + className, e);
        }
    }
}
