package com.aurorawarmup.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportThemeTest {

    @Test
    void parsesEachKnownThemeCaseInsensitively() {
        assertThat(ReportTheme.fromString("default")).isEqualTo(ReportTheme.DEFAULT);
        assertThat(ReportTheme.fromString("COLORADO")).isEqualTo(ReportTheme.COLORADO);
        assertThat(ReportTheme.fromString("Terminal")).isEqualTo(ReportTheme.TERMINAL);
        assertThat(ReportTheme.fromString("swiss")).isEqualTo(ReportTheme.SWISS);
        assertThat(ReportTheme.fromString("blueprint")).isEqualTo(ReportTheme.BLUEPRINT);
        assertThat(ReportTheme.fromString("all")).isEqualTo(ReportTheme.ALL);
    }

    @Test
    void nullOrBlankFallsBackToDefault() {
        assertThat(ReportTheme.fromString(null)).isEqualTo(ReportTheme.DEFAULT);
        assertThat(ReportTheme.fromString("")).isEqualTo(ReportTheme.DEFAULT);
        assertThat(ReportTheme.fromString("   ")).isEqualTo(ReportTheme.DEFAULT);
    }

    @Test
    void unknownValueFailsWithValidOptionsListed() {
        assertThatThrownBy(() -> ReportTheme.fromString("neon"))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("neon")
                .hasMessageContaining("default")
                .hasMessageContaining("colorado")
                .hasMessageContaining("terminal")
                .hasMessageContaining("swiss")
                .hasMessageContaining("blueprint")
                .hasMessageContaining("all");
    }

    @Test
    void concreteThemesExcludesAllSentinel() {
        assertThat(ReportTheme.concreteThemes())
                .containsExactlyInAnyOrder(
                        ReportTheme.DEFAULT, ReportTheme.COLORADO, ReportTheme.TERMINAL,
                        ReportTheme.SWISS, ReportTheme.BLUEPRINT)
                .doesNotContain(ReportTheme.ALL);
    }

    @Test
    void asKeyIsLowercase() {
        assertThat(ReportTheme.COLORADO.asKey()).isEqualTo("colorado");
        assertThat(ReportTheme.DEFAULT.asKey()).isEqualTo("default");
    }
}
