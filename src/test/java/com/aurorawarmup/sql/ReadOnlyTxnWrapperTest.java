package com.aurorawarmup.sql;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReadOnlyTxnWrapperTest {

    @Test
    void safeModeWrapsInReadOnlyTxnAndRollsBack() throws SQLException {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery("SELECT 1")).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, false);

        new ReadOnlyTxnWrapper(false).runOnce(conn, "SELECT 1");

        InOrder order = inOrder(conn, stmt);
        order.verify(conn).setAutoCommit(false);
        order.verify(conn).setReadOnly(true);
        order.verify(conn).createStatement();
        order.verify(stmt).executeQuery("SELECT 1");
        order.verify(conn).rollback();
        verify(rs, atLeast(2)).next();
        verify(rs).close();
        verify(stmt).close();
    }

    @Test
    void safeModeCallsRollbackEvenWhenQueryThrows() throws SQLException {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenReturn(rs);
        when(rs.next()).thenThrow(new SQLException("boom"));

        assertThatThrownBy(() -> new ReadOnlyTxnWrapper(false).runOnce(conn, "SELECT 1"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("boom");
        verify(conn).rollback();
    }

    @Test
    void unsafeModeSkipsTxnSetupAndRollback() throws SQLException {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        new ReadOnlyTxnWrapper(true).runOnce(conn, "INSERT INTO t VALUES (1)");

        verify(conn, never()).setAutoCommit(anyBoolean());
        verify(conn, never()).setReadOnly(anyBoolean());
        verify(conn, never()).rollback();
        verify(stmt).executeQuery("INSERT INTO t VALUES (1)");
        verify(rs).close();
        verify(stmt).close();
    }

    @Test
    void drainsAllRowsBeforeReturning() throws SQLException {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, true, true, false);

        new ReadOnlyTxnWrapper(false).runOnce(conn, "SELECT 1");

        verify(rs, times(5)).next();
    }
}
