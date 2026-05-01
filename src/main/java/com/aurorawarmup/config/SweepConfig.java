package com.aurorawarmup.config;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * YAML-driven sweep configuration. Schema:
 *
 * <pre>
 * base:
 *   acu-min: 0.5
 *   acu-max: 16
 *   sql-file: samples/cpu-bound.sql
 *   warmup-step-duration: 30s
 * matrix:
 *   warmup-initial-sessions: [1, 4]
 *   warmup-multiplier:       [2, 4]
 * cooldown-between-runs: 180s
 * </pre>
 *
 * Cartesian expansion produces (2 × 2) = 4 runs.
 */
public class SweepConfig {

    private static final Pattern DUR = Pattern.compile("^(\\d+)([smh])$");

    private final Map<String, Object> base;
    private final Map<String, List<Object>> matrix;
    private final Duration cooldownBetweenRuns;

    public SweepConfig(Map<String, Object> base, Map<String, List<Object>> matrix, Duration cooldownBetweenRuns) {
        this.base = base;
        this.matrix = matrix;
        this.cooldownBetweenRuns = cooldownBetweenRuns;
    }

    @SuppressWarnings("unchecked")
    public static SweepConfig load(Path yamlPath) throws IOException {
        try (InputStream in = Files.newInputStream(yamlPath)) {
            Map<String, Object> root = new Yaml().load(in);
            Map<String, Object> base = (Map<String, Object>) root.getOrDefault("base", Map.of());
            Map<String, List<Object>> matrix = (Map<String, List<Object>>) root.getOrDefault("matrix", Map.of());
            Duration cooldown = parseDuration(String.valueOf(root.getOrDefault("cooldown-between-runs", "180s")));
            return new SweepConfig(base, matrix, cooldown);
        }
    }

    public Map<String, Object> base() { return base; }
    public Map<String, List<Object>> matrix() { return matrix; }
    public Duration cooldownBetweenRuns() { return cooldownBetweenRuns; }

    public List<RunInstance> expand() {
        List<RunInstance> out = new ArrayList<>();
        List<Map.Entry<String, List<Object>>> dims = new ArrayList<>(matrix.entrySet());
        cartesian(dims, 0, new LinkedHashMap<>(), out);
        return out;
    }

    private void cartesian(List<Map.Entry<String, List<Object>>> dims, int i,
                           LinkedHashMap<String, Object> current, List<RunInstance> out) {
        if (i == dims.size()) {
            Map<String, Object> all = new LinkedHashMap<>(base);
            all.putAll(current);
            String label = current.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining(", "));
            if (label.isEmpty()) label = "run-" + (out.size() + 1);
            out.add(new RunInstance(all, new LinkedHashMap<>(current), label));
            return;
        }
        Map.Entry<String, List<Object>> dim = dims.get(i);
        for (Object v : dim.getValue()) {
            current.put(dim.getKey(), v);
            cartesian(dims, i + 1, current, out);
        }
        current.remove(dim.getKey());
    }

    public static Duration parseDuration(String s) {
        Matcher m = DUR.matcher(s.trim().toLowerCase());
        if (!m.matches()) throw new ConfigException("Bad duration: " + s);
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2)) {
            case "s" -> Duration.ofSeconds(n);
            case "m" -> Duration.ofMinutes(n);
            default -> Duration.ofHours(n);
        };
    }

    public record RunInstance(Map<String, Object> params, Map<String, Object> varyingParams, String label) {}
}
