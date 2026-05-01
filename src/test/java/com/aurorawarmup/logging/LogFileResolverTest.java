package com.aurorawarmup.logging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class LogFileResolverTest {

    @Test
    void defaultsToLogsDirWhenWritable(@TempDir Path logsDir) {
        Path resolved = LogFileResolver.resolve(null, "run", logsDir, Instant.parse("2026-04-23T14:30:12Z"));
        assertThat(resolved.getParent()).isEqualTo(logsDir);
        assertThat(resolved.getFileName().toString())
                .isEqualTo("aurora-pg-warmup-20260423T143012Z-run.log");
    }

    @Test
    void fallsBackToTmpWhenLogsDirUnwritable(@TempDir Path tmp) {
        Path fakeLogs = tmp.resolve("nonexistent-readonly");
        Path resolved = LogFileResolver.resolve(null, "sweep", fakeLogs, Instant.parse("2026-04-23T00:00:00Z"));
        assertThat(resolved.toString()).startsWith(System.getProperty("java.io.tmpdir"));
        assertThat(resolved.getFileName().toString()).contains("sweep");
    }

    @Test
    void honorsExplicitOverride(@TempDir Path tmp) {
        Path override = tmp.resolve("custom.log");
        Path resolved = LogFileResolver.resolve(override, "run", tmp, Instant.now());
        assertThat(resolved).isEqualTo(override);
    }

    @Test
    void defaultLogsDirIsSlashLogs() {
        assertThat(LogFileResolver.defaultLogsDir()).isEqualTo(java.nio.file.Path.of("/logs"));
    }
}
