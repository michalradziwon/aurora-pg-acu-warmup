package com.aurorawarmup.logging;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

public final class LogFileResolver {

    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private LogFileResolver() {}

    public static Path resolve(Path override, String subcommand, Path logsDir, Instant now) {
        if (override != null) return override;
        String filename = "aurora-pg-warmup-" + TS.format(now) + "-" + subcommand + ".log";
        if (logsDir != null && Files.isDirectory(logsDir) && Files.isWritable(logsDir)) {
            return logsDir.resolve(filename);
        }
        return Paths.get(System.getProperty("java.io.tmpdir"), filename);
    }

    public static Path defaultLogsDir() {
        return Paths.get("/logs");
    }
}
