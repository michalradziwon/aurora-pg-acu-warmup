package com.aurorawarmup.report;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Picks human-readable labels for a list of run summaries based on which fields differ across them. */
public final class LabelAutoDetector {

    private LabelAutoDetector() {}

    public static List<String> autoDetect(List<JsonNode> summaries, List<String> labelBy) {
        if (summaries.isEmpty()) return List.of();
        List<String> keys = labelBy == null || labelBy.isEmpty() ? findDiffering(summaries) : labelBy;

        if ((labelBy == null || labelBy.isEmpty()) && keys.contains("run_label") && allHaveNonEmptyRunLabel(summaries)) {
            return summaries.stream().map(s -> valueAsString(s, "run_label")).collect(Collectors.toList());
        }

        if (keys.isEmpty()) {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < summaries.size(); i++) out.add("run-" + (i + 1));
            return out;
        }
        return summaries.stream()
                .map(s -> keys.stream().map(k -> k + "=" + valueAsString(s, k)).collect(Collectors.joining(", ")))
                .collect(Collectors.toList());
    }

    public static List<String> findDiffering(List<JsonNode> nodes) {
        if (nodes.isEmpty()) return List.of();
        JsonNode first = nodes.get(0);
        Set<String> keys = new LinkedHashSet<>();
        first.fieldNames().forEachRemaining(keys::add);
        List<String> differing = new ArrayList<>();
        for (String k : keys) {
            String v0 = valueAsString(first, k);
            for (int i = 1; i < nodes.size(); i++) {
                if (!v0.equals(valueAsString(nodes.get(i), k))) { differing.add(k); break; }
            }
        }
        return differing;
    }

    private static boolean allHaveNonEmptyRunLabel(List<JsonNode> summaries) {
        for (JsonNode s : summaries) {
            JsonNode v = s.get("run_label");
            if (v == null || v.isNull() || v.asText().isEmpty()) return false;
        }
        return true;
    }

    private static String valueAsString(JsonNode node, String key) {
        JsonNode v = node.get(key);
        return v == null || v.isNull() ? "" : v.asText();
    }
}
