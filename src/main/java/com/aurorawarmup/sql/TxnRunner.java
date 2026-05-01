package com.aurorawarmup.sql;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Strategy for executing one iteration of the load-test query against a connection.
 * Production impl is {@link ReadOnlyTxnWrapper}; tests inject fakes.
 */
@FunctionalInterface
public interface TxnRunner {
    void runOnce(Connection conn, String sql) throws SQLException;
}
