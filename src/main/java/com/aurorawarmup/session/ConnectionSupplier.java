package com.aurorawarmup.session;

import java.sql.Connection;
import java.sql.SQLException;

/** A SAM that opens a fresh JDBC connection. {@code SQLException}-friendly cousin of {@code Supplier<Connection>}. */
@FunctionalInterface
public interface ConnectionSupplier {
    Connection get() throws SQLException;
}
