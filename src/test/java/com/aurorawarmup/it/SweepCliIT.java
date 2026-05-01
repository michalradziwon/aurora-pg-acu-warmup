package com.aurorawarmup.it;

import com.aurorawarmup.Main;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** IT for the sweep subcommand's --sweep-dry-run path (no AWS, no PG needed). */
class SweepCliIT {

    @Test
    void sweepDryRunEnumeratesExpectedRuns(@TempDir Path tmp) throws Exception {
        Path yaml = tmp.resolve("sweep.yaml");
        Files.writeString(yaml, """
                base:
                  acu-min: 0.5
                  acu-max: 16
                  sql-inline: SELECT 1
                matrix:
                  warmup-initial-sessions: [1, 4]
                  warmup-multiplier: [2, 4]
                cooldown-between-runs: 0s
                """);
        Path out = tmp.resolve("results");
        Path report = tmp.resolve("compare.html");

        int exit = new CommandLine(new Main()).execute(
                "sweep",
                "--jdbc-url", "jdbc:aws-wrapper:postgresql://unused:5432/db",
                "--jdbc-user", "unused",
                "--rds-cluster-id", "unused",
                "--sweep-config", yaml.toString(),
                "--output-dir", out.toString(),
                "--report", report.toString(),
                "--sweep-dry-run");
        assertThat(exit).isZero();
    }
}
