package com.aurorawarmup.sql;

import com.aurorawarmup.config.ConfigException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlSourceTest {

    @Test
    void inlineKeepsSimpleStatement() {
        assertThat(SqlSource.fromInline("SELECT 1").sql()).isEqualTo("SELECT 1");
    }

    @Test
    void inlineStripsTrailingSemicolonAndWhitespace() {
        assertThat(SqlSource.fromInline("SELECT 1;").sql()).isEqualTo("SELECT 1");
        assertThat(SqlSource.fromInline("  SELECT 1 ;  \n").sql()).isEqualTo("SELECT 1");
    }

    @Test
    void inlineRejectsBlank() {
        assertThatThrownBy(() -> SqlSource.fromInline(null))
                .isInstanceOf(ConfigException.class);
        assertThatThrownBy(() -> SqlSource.fromInline(""))
                .isInstanceOf(ConfigException.class);
        assertThatThrownBy(() -> SqlSource.fromInline("   "))
                .isInstanceOf(ConfigException.class);
        assertThatThrownBy(() -> SqlSource.fromInline(";"))
                .isInstanceOf(ConfigException.class);
    }

    @Test
    void inlineRejectsMultipleStatements() {
        assertThatThrownBy(() -> SqlSource.fromInline("SELECT 1; SELECT 2"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("single statement");
        assertThatThrownBy(() -> SqlSource.fromInline("SELECT 1; SELECT 2;"))
                .isInstanceOf(ConfigException.class);
    }

    @Test
    void semicolonInsideSingleQuotedLiteralIsAllowed() {
        assertThat(SqlSource.fromInline("SELECT 'a;b' AS x").sql())
                .isEqualTo("SELECT 'a;b' AS x");
    }

    @Test
    void escapedSingleQuoteInsideStringIsHandled() {
        assertThat(SqlSource.fromInline("SELECT 'a''b;c' AS x").sql())
                .isEqualTo("SELECT 'a''b;c' AS x");
    }

    @Test
    void semicolonInsideDoubleQuotedIdentifierIsAllowed() {
        assertThat(SqlSource.fromInline("SELECT \"col;name\" FROM t").sql())
                .isEqualTo("SELECT \"col;name\" FROM t");
    }

    @Test
    void semicolonInsideLineCommentIsAllowed() {
        String in = "SELECT 1 -- comment ; here\n  FROM t";
        assertThat(SqlSource.fromInline(in).sql()).isEqualTo(in.trim());
    }

    @Test
    void semicolonInsideBlockCommentIsAllowed() {
        String in = "SELECT 1 /* a ; b */ FROM t";
        assertThat(SqlSource.fromInline(in).sql()).isEqualTo(in);
    }

    @Test
    void fromFileReadsAndValidates(@TempDir Path tmp) throws Exception {
        Path p = tmp.resolve("q.sql");
        Files.writeString(p, "SELECT count(*) FROM users;\n");
        assertThat(SqlSource.fromFile(p).sql()).isEqualTo("SELECT count(*) FROM users");
    }

    @Test
    void fromFileFailsForMissingPath(@TempDir Path tmp) {
        Path p = tmp.resolve("nonexistent.sql");
        assertThatThrownBy(() -> SqlSource.fromFile(p))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining(p.toString());
    }
}
