package com.aurorawarmup.it;

import com.aurorawarmup.Main;
import com.aurorawarmup.metrics.CsvRowWriter;
import com.aurorawarmup.metrics.Sample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** IT that drives the compare CLI subcommand against synthetic run dirs. */
class CompareIT {

    private Path makeRun(Path parent, String name, String label, int peak, int sustain) throws Exception {
        Path dir = parent.resolve(name);
        Files.createDirectories(dir);
        try (CsvRowWriter w = new CsvRowWriter(dir.resolve("timeseries.csv"))) {
            w.writeHeader();
            for (int i = 0; i < 10; i++) {
                w.writeRow(new Sample(
                        Instant.ofEpochSecond(i), i * 1000L,
                        i < 5 ? "WARMUP_RAMP" : "SEARCH_DOWN",
                        2.0 + i * 0.5, 0.5, 16.0, 4, 25.0, 2048.0, 12.3,
                        peak, peak, 100L * (i + 1), 0L, 0L, 50.0,
                        2L, 5L, 10L, 0.5, 256L, 0.2, null));
            }
        }
        Files.writeString(dir.resolve("summary.json"),
                String.format("""
                        {"run_label":"%s","cluster_id":"c-1","acu_min":0.5,"acu_max":16.0,
                         "warmup_peak_sessions":%d,"min_sustain_sessions":%d,
                         "warmup_duration_ms":120000,"queries_completed":1000,"queries_failed":0,
                         "warmup_capped":false,"failover_recovered":0}
                        """, label, peak, sustain));
        return dir;
    }

    @Test
    void compareThreeRunsThroughCliProducesOverlayHtml(@TempDir Path tmp) throws Exception {
        Path a = makeRun(tmp, "a", "alpha", 4, 2);
        Path b = makeRun(tmp, "b", "beta", 8, 4);
        Path c = makeRun(tmp, "c", "gamma", 16, 8);
        Path out = tmp.resolve("compare.html");

        int exit = new CommandLine(new Main()).execute(
                "compare", "--runs", a + "," + b + "," + c, "--output", out.toString());
        assertThat(exit).isZero();
        assertThat(Files.exists(out)).isTrue();

        String html = Files.readString(out);
        assertThat(html).contains("compare report");
        assertThat(html).contains("alpha").contains("beta").contains("gamma");
        assertThat(html).contains("\"runs\":[");
    }
}
