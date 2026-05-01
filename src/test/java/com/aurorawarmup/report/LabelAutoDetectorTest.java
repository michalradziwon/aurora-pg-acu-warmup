package com.aurorawarmup.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabelAutoDetectorTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void runLabelShortcutWhenAllSetAndDifferent() throws Exception {
        List<JsonNode> in = List.of(
                om.readTree("{\"run_label\":\"alpha\",\"acu_min\":1}"),
                om.readTree("{\"run_label\":\"beta\",\"acu_min\":1}"));
        assertThat(LabelAutoDetector.autoDetect(in, List.of()))
                .containsExactly("alpha", "beta");
    }

    @Test
    void autoLabelsByDifferingFieldsWhenRunLabelMissing() throws Exception {
        List<JsonNode> in = List.of(
                om.readTree("{\"acu_min\":1,\"warmup_initial_sessions\":1}"),
                om.readTree("{\"acu_min\":1,\"warmup_initial_sessions\":4}"));
        List<String> labels = LabelAutoDetector.autoDetect(in, List.of());
        assertThat(labels).hasSize(2);
        assertThat(labels.get(0)).contains("warmup_initial_sessions=1");
        assertThat(labels.get(1)).contains("warmup_initial_sessions=4");
    }

    @Test
    void labelByExplicitKeyWins() throws Exception {
        List<JsonNode> in = List.of(
                om.readTree("{\"run_label\":\"alpha\",\"acu_min\":1}"),
                om.readTree("{\"run_label\":\"beta\",\"acu_min\":2}"));
        List<String> labels = LabelAutoDetector.autoDetect(in, List.of("acu_min"));
        assertThat(labels).containsExactly("acu_min=1", "acu_min=2");
    }

    @Test
    void fallbackToRunIndexWhenNothingDiffers() throws Exception {
        List<JsonNode> in = List.of(
                om.readTree("{\"acu_min\":1}"),
                om.readTree("{\"acu_min\":1}"));
        assertThat(LabelAutoDetector.autoDetect(in, List.of()))
                .containsExactly("run-1", "run-2");
    }

    @Test
    void findDifferingHandlesEmptyInput() {
        assertThat(LabelAutoDetector.findDiffering(List.of())).isEmpty();
    }
}
