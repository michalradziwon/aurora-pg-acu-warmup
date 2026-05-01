package com.aurorawarmup.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportThemeResolverTest {

    @Test
    void cliWinsOverEnvAndSweepYaml() {
        ReportTheme t = ReportThemeResolver.resolve("colorado", "terminal", "swiss");
        assertThat(t).isEqualTo(ReportTheme.COLORADO);
    }

    @Test
    void envWinsOverSweepYamlWhenCliAbsent() {
        ReportTheme t = ReportThemeResolver.resolve(null, "terminal", "swiss");
        assertThat(t).isEqualTo(ReportTheme.TERMINAL);
    }

    @Test
    void sweepYamlWinsOverDefaultWhenCliAndEnvAbsent() {
        ReportTheme t = ReportThemeResolver.resolve(null, null, "swiss");
        assertThat(t).isEqualTo(ReportTheme.SWISS);
    }

    @Test
    void fallsBackToDefaultWhenAllSourcesAbsent() {
        assertThat(ReportThemeResolver.resolve(null, null, null)).isEqualTo(ReportTheme.DEFAULT);
        assertThat(ReportThemeResolver.resolve("", "", "")).isEqualTo(ReportTheme.DEFAULT);
        assertThat(ReportThemeResolver.resolve("   ", null, null)).isEqualTo(ReportTheme.DEFAULT);
    }

    @Test
    void blankCliFallsThroughToLowerPrecedenceLayers() {
        assertThat(ReportThemeResolver.resolve("", "terminal", null)).isEqualTo(ReportTheme.TERMINAL);
        assertThat(ReportThemeResolver.resolve("   ", null, "blueprint")).isEqualTo(ReportTheme.BLUEPRINT);
    }

    @Test
    void invalidCliValueFailsEvenWhenEnvHasValidFallback() {
        assertThatThrownBy(() -> ReportThemeResolver.resolve("neon", "colorado", null))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("neon");
    }

    @Test
    void resolveFromEnvReadsSystemEnvVar() {
        ReportTheme t = ReportThemeResolver.resolveFromEnv(null, "swiss");
        assertThat(t).isIn(ReportTheme.SWISS, ReportTheme.fromString(System.getenv(ReportThemeResolver.ENV_VAR)));
    }
}
