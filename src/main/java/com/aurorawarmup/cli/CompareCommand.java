package com.aurorawarmup.cli;

import com.aurorawarmup.report.CompareReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

@Command(
    name = "compare",
    mixinStandardHelpOptions = true,
    description = "Render a compare HTML report across a list of existing run directories."
)
public class CompareCommand implements Callable<Integer> {

    private static final Logger LOG = LoggerFactory.getLogger(CompareCommand.class);

    @Option(names = "--runs", required = true, split = ",",
            description = "Comma-separated paths to run directories") List<Path> runDirs;
    @Option(names = "--output", required = true,
            description = "Output HTML path") Path outputHtml;
    @Option(names = "--label-by", split = ",",
            description = "Comma-separated summary.json keys to label runs by (default: auto-detect)")
    List<String> labelBy = List.of();

    @Override
    public Integer call() throws Exception {
        Path written = new CompareReport().write(runDirs, labelBy, outputHtml);
        LOG.info("compare report: {}", written);
        return 0;
    }
}
