package com.aurorawarmup.session;

import com.aurorawarmup.config.ConfigException;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

/**
 * HikariCP-backed connection pool sized to the orchestrator's current
 * {@code targetSessions}. Workers borrow per query and return on close — at
 * any moment, at most {@code currentSize} connections are open to the
 * cluster (modulo AWS JDBC Wrapper monitoring overhead from {@code failover2}
 * / {@code efm2}, which is per-host not per-borrow).
 *
 * <p>Configured for load testing: {@code idleTimeout=0} and {@code maxLifetime=0}
 * so connections are kept warm for the entire run rather than cycled. This
 * matches the user-visible "8 sessions == 8 RDS connections" intent — without
 * eviction, the pool stays at exactly the requested size during a stable
 * step and during transitions.</p>
 *
 * <p>The pool is lazy-initialized on the first {@link #dataSource()} call
 * (or eagerly if {@code build()} is used). Tests can use {@code buildLazy()}
 * to inspect properties without opening any real JDBC connection.</p>
 */
public final class JdbcPool implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcPool.class);

    private static final String WRAPPER_PREFIX = "jdbc:aws-wrapper:";
    private static final String PG_PREFIX = "jdbc:postgresql:";
    private static final String WRAPPER_DRIVER = "software.amazon.jdbc.Driver";
    private static final String PG_DRIVER = "org.postgresql.Driver";

    private final String effectiveJdbcUrl;
    private final Properties dataSourceProperties;
    private final int initialSize;
    private final boolean lazy;
    private volatile HikariDataSource ds;

    private JdbcPool(Builder b, boolean lazy) {
        loadDriver(WRAPPER_DRIVER);
        loadDriver(PG_DRIVER);
        this.effectiveJdbcUrl = normalizeUrl(b.jdbcUrl, b.skipJdbcUrlRewrite);
        this.dataSourceProperties = buildProps(b.user, b.password, b.plugins);
        this.initialSize = b.initialSize;
        this.lazy = lazy;
        if (!lazy) initIfNeeded();
    }

    public static Builder builder() { return new Builder(); }

    public String effectiveJdbcUrl() { return effectiveJdbcUrl; }

    public Properties dataSourceProperties() {
        Properties copy = new Properties();
        copy.putAll(dataSourceProperties);
        return copy;
    }

    /** Returns the underlying HikariDataSource, opening it lazily on first call. */
    public DataSource dataSource() {
        initIfNeeded();
        return ds;
    }

    /**
     * Resize the pool to {@code n} connections. min == max so the pool stays
     * exactly at the requested size — important for the "N sessions == N
     * connections" semantic the load test promises. Clamped to {@code >= 1}
     * because HikariCP rejects 0 (we still want one warm connection during
     * cooldown rather than forcing reconnect on the next ramp).
     */
    public void resize(int n) {
        initIfNeeded();
        int target = Math.max(1, n);
        int previous = ds.getMaximumPoolSize();
        ds.setMaximumPoolSize(target);
        ds.setMinimumIdle(target);
        if (target < previous) {
            // Force-evict excess idle connections immediately. With idleTimeout=0
            // HikariCP would otherwise keep them around indefinitely, and the
            // user-facing "N sessions == N connections" promise would lag the
            // shrink by however long until the next natural eviction.
            ds.getHikariPoolMXBean().softEvictConnections();
        }
        LOG.info("JdbcPool resized to {} (clamped from request={})", target, n);
    }

    public int currentSize() {
        if (ds == null) return 0;
        return ds.getHikariPoolMXBean() == null ? 0 : ds.getHikariPoolMXBean().getTotalConnections();
    }

    @Override
    public void close() {
        if (ds != null && !ds.isClosed()) {
            ds.close();
        }
    }

    private synchronized void initIfNeeded() {
        if (ds != null) return;
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(effectiveJdbcUrl);
        cfg.setDataSourceProperties(dataSourceProperties);
        cfg.setMaximumPoolSize(initialSize);
        cfg.setMinimumIdle(initialSize);
        // Load-test tuning: never reap, keep connections warm for the run.
        cfg.setIdleTimeout(0);
        cfg.setMaxLifetime(0);
        cfg.setKeepaliveTime(0);
        cfg.setConnectionTimeout(30_000);   // 30s wait for borrow under contention
        cfg.setValidationTimeout(5_000);
        cfg.setPoolName("aurora-pg-warmup-pool");
        // Don't run an init SQL — wrapper plugins handle topology discovery on first connect.
        ds = new HikariDataSource(cfg);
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

    public static final class Builder {
        private String jdbcUrl, user, password = "";
        private WrapperPluginConfig plugins = WrapperPluginConfig.empty();
        private int initialSize = 1;
        private boolean skipJdbcUrlRewrite;

        public Builder jdbcUrl(String s) { this.jdbcUrl = s; return this; }
        public Builder user(String s) { this.user = s; return this; }
        public Builder password(String s) { this.password = s; return this; }
        public Builder plugins(WrapperPluginConfig p) { this.plugins = p; return this; }
        public Builder initialSize(int n) {
            if (n < 1) throw new IllegalArgumentException("initialSize must be >= 1, got " + n);
            this.initialSize = n;
            return this;
        }
        public Builder skipJdbcUrlRewrite(boolean b) { this.skipJdbcUrlRewrite = b; return this; }

        public JdbcPool build() { return new JdbcPool(this, false); }
        public JdbcPool buildLazy() { return new JdbcPool(this, true); }
    }
}
