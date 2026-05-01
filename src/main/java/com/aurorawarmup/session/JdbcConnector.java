package com.aurorawarmup.session;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/**
 * Test seam wrapping {@link DriverManager#getConnection(String, Properties)}.
 * Production uses {@link DefaultJdbcConnector}; tests provide a recording fake.
 */
@FunctionalInterface
public interface JdbcConnector {
    Connection connect(String url, Properties props) throws SQLException;

    final class DefaultJdbcConnector implements JdbcConnector {
        @Override
        public Connection connect(String url, Properties props) throws SQLException {
            return DriverManager.getConnection(url, props);
        }
    }
}
