package com.aurorawarmup.report;

import com.aurorawarmup.metrics.CsvRowWriter;
import com.aurorawarmup.metrics.Sample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CompareReportTest {

    @Test
    void rendersCompareHtmlAcrossTwoRuns(@TempDir Path tmp) throws Exception {
        Path a = makeRun(tmp, "run-1", "alpha", 8, 4);
        Path b = makeRun(tmp, "run-2", "beta", 16, 8);

        Path out = tmp.resolve("compare.html");
        Path written = new CompareReport().write(List.of(a, b), List.of(), out);

        assertThat(written).isEqualTo(out);
        assertThat(Files.exists(out)).isTrue();
        String html = Files.readString(out);
        assertThat(html).contains("compare report");
        assertThat(html).contains("alpha"); // run_label propagated as label
        assertThat(html).contains("beta");
        assertThat(html).contains("\"runs\":[");
    }

    private static Path makeRun(Path tmp, String dirName, String label, int peak, int sustain) throws Exception {
        Path d = tmp.resolve(dirName);
        Files.createDirectories(d);
        try (CsvRowWriter w = new CsvRowWriter(d.resolve("timeseries.csv"))) {
            w.writeHeader();
            w.writeRow(new Sample(
                    Instant.parse("2026-04-23T14:30:12Z"), 0L, "WARMUP_RAMP",
                    8.0, 1.0, 16.0, 5, 50.0, 1900.0, 14.0,
                    peak, peak, 100L, 0L, 0L, 50.0, 1L, 5L, 10L, 0.5, 256L, 0.2, null));
        }
        Files.writeString(d.resolve("summary.json"),
                String.format("{\"run_label\":\"%s\",\"warmup_peak_sessions\":%d,\"min_sustain_sessions\":%d," +
                        "\"queries_completed\":100,\"warmup_duration_ms\":60000}",
                        label, peak, sustain));
        return d;
    }
}
