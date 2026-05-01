package com.aurorawarmup;

import com.aurorawarmup.cli.CompareCommand;
import com.aurorawarmup.cli.LazyAcuAdjustmentCommand;
import com.aurorawarmup.cli.LazySweepCommand;
import com.aurorawarmup.cli.LazySweepRebuildReportCommand;
import com.aurorawarmup.cli.RunCommand;
import com.aurorawarmup.cli.SweepCommand;
import com.aurorawarmup.config.ConfigException;
import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(
    name = "aurora-pg-warmup",
    mixinStandardHelpOptions = true,
    version = "aurora-pg-warmup 0.2.15-SNAPSHOT",
    subcommands = {
        RunCommand.class,
        CompareCommand.class,
        SweepCommand.class,
        LazyAcuAdjustmentCommand.class,
        LazySweepCommand.class,
        LazySweepRebuildReportCommand.class
    },
    description = "Characterize Aurora Postgres Serverless v2 ACU scaling under direct JDBC load."
)
public class Main implements Runnable {

    @Override public void run() { new CommandLine(this).usage(System.out); }

    public static void main(String[] args) {
        configureLogFile(args);
        System.exit(new CommandLine(new Main())
                .setExecutionExceptionHandler(Main::handleExecutionException)
                .execute(args));
    }

    static int handleExecutionException(Exception ex,
                                        CommandLine cmd,
                                        CommandLine.ParseResult parseResult) throws Exception {
        if (ex instanceof ConfigException) {
            cmd.getErr().println(cmd.getColorScheme().errorText("error: " + ex.getMessage()));
            return 2;
        }
        throw ex;
    }

    static void configureLogFile(String[] args) {
        if (System.getProperty("LOG_FILE") != null || System.getenv("LOG_FILE") != null) return;
        String subcommand = "cli";
        for (String a : args) {
            if (!a.startsWith("-")) { subcommand = a; break; }
        }
        java.nio.file.Path resolved = com.aurorawarmup.logging.LogFileResolver.resolve(
                null, subcommand, com.aurorawarmup.logging.LogFileResolver.defaultLogsDir(), java.time.Instant.now());
        System.setProperty("LOG_FILE", resolved.toString());
    }
}
