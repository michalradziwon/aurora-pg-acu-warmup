package com.aurorawarmup.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SweepConfigTest {

    @Test
    void parsesDuration() {
        assertThat(SweepConfig.parseDuration("30s")).isEqualTo(Duration.ofSeconds(30));
        assertThat(SweepConfig.parseDuration("5m")).isEqualTo(Duration.ofMinutes(5));
        assertThat(SweepConfig.parseDuration("2h")).isEqualTo(Duration.ofHours(2));
    }

    @Test
    void parseDurationRejectsUnknownFormat() {
        assertThatThrownBy(() -> SweepConfig.parseDuration("forever"))
                .isInstanceOf(ConfigException.class);
    }

    @Test
    void cartesianExpandsTwoDimensionsToFourRuns() {
        SweepConfig cfg = new SweepConfig(
                Map.of("acu-min", 1, "acu-max", 16),
                Map.of("warmup-initial-sessions", List.of(1, 4),
                       "warmup-multiplier", List.of(2, 4)),
                Duration.ofSeconds(30));
        List<SweepConfig.RunInstance> runs = cfg.expand();
        assertThat(runs).hasSize(4);
        // First instance has both varied dims at first value
        assertThat(runs.get(0).varyingParams())
                .containsEntry("warmup-initial-sessions", 1)
                .containsEntry("warmup-multiplier", 2);
        // Each instance carries the base + its varied params
        for (SweepConfig.RunInstance r : runs) {
            assertThat(r.params()).containsEntry("acu-min", 1);
            assertThat(r.params()).containsEntry("acu-max", 16);
        }
    }

    @Test
    void emptyMatrixYieldsSingleBaseRun() {
        SweepConfig cfg = new SweepConfig(Map.of("acu-min", 1), Map.of(), Duration.ofSeconds(0));
        List<SweepConfig.RunInstance> runs = cfg.expand();
        assertThat(runs).hasSize(1);
        assertThat(runs.get(0).label()).startsWith("run-");
    }

    @Test
    void loadsFromYaml(@TempDir Path tmp) throws Exception {
        Path yaml = tmp.resolve("sweep.yaml");
        Files.writeString(yaml, """
                base:
                  acu-min: 0.5
                  acu-max: 16
                matrix:
                  warmup-initial-sessions: [1, 4]
                cooldown-between-runs: 60s
                """);
        SweepConfig cfg = SweepConfig.load(yaml);
        assertThat(cfg.cooldownBetweenRuns()).isEqualTo(Duration.ofSeconds(60));
        assertThat(cfg.expand()).hasSize(2);
    }
}
