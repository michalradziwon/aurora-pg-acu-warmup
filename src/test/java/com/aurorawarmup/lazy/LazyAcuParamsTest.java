package com.aurorawarmup.lazy;

import com.aurorawarmup.config.ConfigException;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LazyAcuParamsTest {

    @Test
    void validParamsAccepted() {
        LazyAcuParams p = new LazyAcuParams(1.0, 256.0, 128.0, 8.0,
                Duration.ofMinutes(10), Duration.ofMinutes(60));
        assertThat(p.rangeMin()).isEqualTo(1.0);
        assertThat(p.rangeMax()).isEqualTo(256.0);
        assertThat(p.warmed()).isEqualTo(128.0);
        assertThat(p.dropMax()).isEqualTo(8.0);
    }

    @Test
    void rangeMinNotLessThanMaxRejected() {
        assertThatThrownBy(() -> new LazyAcuParams(10.0, 5.0, 7.0, 3.0,
                Duration.ofMinutes(10), Duration.ofMinutes(60)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("range-min");
    }

    @Test
    void rangeMinEqualToMaxRejected() {
        assertThatThrownBy(() -> new LazyAcuParams(8.0, 8.0, 8.0, 8.0,
                Duration.ofMinutes(10), Duration.ofMinutes(60)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("range-min");
    }

    @Test
    void warmedOutsideRangeRejected() {
        assertThatThrownBy(() -> new LazyAcuParams(1.0, 8.0, 16.0, 4.0,
                Duration.ofMinutes(10), Duration.ofMinutes(60)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("warmed");
    }

    @Test
    void dropMaxAboveWarmedRejected() {
        assertThatThrownBy(() -> new LazyAcuParams(1.0, 256.0, 16.0, 32.0,
                Duration.ofMinutes(10), Duration.ofMinutes(60)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("drop-max");
    }

    @Test
    void dropMaxBelowRangeMinRejected() {
        assertThatThrownBy(() -> new LazyAcuParams(2.0, 256.0, 128.0, 1.0,
                Duration.ofMinutes(10), Duration.ofMinutes(60)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("drop-max");
    }

    @Test
    void rangeMinNonPositiveRejected() {
        assertThatThrownBy(() -> new LazyAcuParams(0.0, 256.0, 128.0, 1.0,
                Duration.ofMinutes(10), Duration.ofMinutes(60)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("range-min");
    }

    @Test
    void zeroOrNegativeDurationsRejected() {
        assertThatThrownBy(() -> new LazyAcuParams(1.0, 256.0, 128.0, 8.0,
                Duration.ZERO, Duration.ofMinutes(60)))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("settle-duration");
        assertThatThrownBy(() -> new LazyAcuParams(1.0, 256.0, 128.0, 8.0,
                Duration.ofMinutes(10), Duration.ZERO))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("phase-timeout");
    }
}
