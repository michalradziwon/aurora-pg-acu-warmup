package com.aurorawarmup.report;

import com.aurorawarmup.metrics.CsvRowWriter;
import com.aurorawarmup.metrics.Sample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class SingleRunReportTest {

    @Test
    void rendersHtmlContainingKeyMarkers(@TempDir Path tmp) throws Exception {
        Path runDir = tmp.resolve("run-1");
        Files.createDirectories(runDir);
        try (CsvRowWriter w = new CsvRowWriter(runDir.resolve("timeseries.csv"))) {
            w.writeHeader();
            w.writeRow(new Sample(
                    Instant.parse("2026-04-23T14:30:12Z"), 0L, "WARMUP_RAMP",
                    7.5, 1.0, 16.0, 4, 42.0, 2048.0, 12.3,
                    8, 8, 100L, 0L, 0L, 50.0, 1L, 5L, 10L, 0.5, 256L, 0.2, null));
        }
        Files.writeString(runDir.resolve("summary.json"),
                "{\"cluster_id\":\"c-1\",\"acu_min\":1.0,\"acu_max\":16.0," +
                "\"warmup_peak_sessions\":8,\"min_sustain_sessions\":2," +
                "\"warmup_duration_ms\":120000,\"queries_completed\":100}");

        Path report = new SingleRunReport().write(runDir, "smoke-test");
        assertThat(report).isEqualTo(runDir.resolve("report.html"));
        assertThat(Files.exists(report)).isTrue();
        String html = Files.readString(report);
        assertThat(html).contains("aurora-pg-warmup");
        assertThat(html).contains("<title>aurora-pg-warmup");
        // Vendored uPlot should be inlined
        assertThat(html).contains("uPlot");
        // Run-data JSON injected
        assertThat(html).contains("\"label\":\"smoke-test\"");
        assertThat(html).contains("\"cluster_id\":\"c-1\"");
        // Template's </ escaping check survived: nothing inside the JSON payload
        // may close the application/json script block.
        int jsonStart = html.indexOf("id=\"run-data\">");
        int jsonEnd = html.indexOf("</script>", jsonStart);
        String jsonInside = html.substring(jsonStart, jsonEnd);
        assertThat(jsonInside).doesNotContain("</");
    }
}
