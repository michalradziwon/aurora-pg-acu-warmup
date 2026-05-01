package com.aurorawarmup.sql;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Strategy for executing the load-test query against a {@link Connection}.
 *
 * <p>Default (safe) mode wraps each call in {@code BEGIN ISOLATION LEVEL READ COMMITTED
 * READ ONLY; <query>; ROLLBACK;}, expressed via JDBC API ({@link Connection#setAutoCommit},
 * {@link Connection#setReadOnly}, {@link Connection#rollback}). This makes the load test
 * safe to run against an unfamiliar database — it cannot accidentally write.</p>
 *
 * <p>Unsafe mode (opted into via {@code --unsafe-write}) skips the txn dance entirely and
 * executes the query as-is. Used for write-load characterization.</p>
 */
public final class ReadOnlyTxnWrapper implements TxnRunner {

    private final boolean unsafeWrite;

    public ReadOnlyTxnWrapper(boolean unsafeWrite) { this.unsafeWrite = unsafeWrite; }

    public boolean isUnsafeWrite() { return unsafeWrite; }

    @Override
    public void runOnce(Connection conn, String sql) throws SQLException {
        if (unsafeWrite) {
            executeAndDrain(conn, sql);
            return;
        }
        conn.setAutoCommit(false);
        conn.setReadOnly(true);
        try {
            executeAndDrain(conn, sql);
        } finally {
            try { conn.rollback(); } catch (SQLException ignored) { /* best effort */ }
        }
    }

    private static void executeAndDrain(Connection conn, String sql) throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) { /* discard rows */ }
        }
    }
}
