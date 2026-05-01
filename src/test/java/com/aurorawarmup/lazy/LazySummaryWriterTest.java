package com.aurorawarmup.lazy;

import com.aurorawarmup.aws.AcuConfig;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LazySummaryWriterTest {

    private LazyAcuResult sample() {
        return new LazyAcuResult(
                new AcuConfig(2.0, 64.0),
                List.of(
                        new LazyAcuResult.PhaseRow(LazyPhase.LAZY_FLOOR, 1.0, 1.0, true, Duration.ofSeconds(47), 1.0, java.util.List.of()),
                        new LazyAcuResult.PhaseRow(LazyPhase.LAZY_WARMUP, 128.0, 256.0, true, Duration.ofSeconds(12), 128.0, java.util.List.of()),
                        new LazyAcuResult.PhaseRow(LazyPhase.LAZY_DROP, 1.0, 8.0, true, Duration.ofSeconds(93), 1.0, java.util.List.of()),
                        new LazyAcuResult.PhaseRow(LazyPhase.LAZY_SETTLE, 1.0, 256.0, true, Duration.ofSeconds(600), 1.2, java.util.List.of()),
                        new LazyAcuResult.PhaseRow(LazyPhase.LAZY_RESTORE, 2.0, 64.0, true, Duration.ZERO, null, java.util.List.of())));
    }

    @Test
    void prettyPrintsResultTableToStdout() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new LazySummaryWriter().printTable("c-1", sample(), new PrintStream(out));
        String s = out.toString();
        assertThat(s).contains("LAZY_WARMUP");
        assertThat(s).contains("12s");
        assertThat(s).contains("[2.0 .. 64.0]");
        assertThat(s).contains("headline");
    }

    @Test
    void writesSummaryJson() throws Exception {
        Path tmp = Files.createTempFile("summary", ".json");
        new LazySummaryWriter().writeJson("c-1", sample(), tmp);
        String json = Files.readString(tmp);
        assertThat(json).contains("\"cluster_id\":\"c-1\"");
        assertThat(json).contains("\"phase\":\"LAZY_WARMUP\"");
        assertThat(json).contains("\"wall_clock_s\":12");
    }
}
