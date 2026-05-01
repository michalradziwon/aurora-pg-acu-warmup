package com.aurorawarmup.cli;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class CliDurationConverterTest {
    @Test void parses() {
        CliDurationConverter c = new CliDurationConverter();
        assertThat(c.convert("5m")).isEqualTo(Duration.ofMinutes(5));
        assertThat(c.convert("180s")).isEqualTo(Duration.ofSeconds(180));
        assertThat(c.convert("2h")).isEqualTo(Duration.ofHours(2));
    }

    @Test void parsesMilliseconds() {
        CliDurationConverter c = new CliDurationConverter();
        assertThat(c.convert("500ms")).isEqualTo(Duration.ofMillis(500));
        assertThat(c.convert("1ms")).isEqualTo(Duration.ofMillis(1));
        assertThat(c.convert("2500ms")).isEqualTo(Duration.ofMillis(2500));
    }

    @Test void msSuffixDoesNotCollideWithMinutes() {
        CliDurationConverter c = new CliDurationConverter();
        assertThat(c.convert("5m")).isEqualTo(Duration.ofMinutes(5));
        assertThat(c.convert("5ms")).isEqualTo(Duration.ofMillis(5));
    }
}
