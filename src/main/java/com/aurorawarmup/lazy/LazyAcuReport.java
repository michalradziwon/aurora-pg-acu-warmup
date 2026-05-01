package com.aurorawarmup.lazy;

import com.aurorawarmup.report.Templates;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders {@code lazy-acu-report.html} for one lazy-acu-adjustment run dir.
 *
 * <p>The template consumes a single JSON blob with this shape:</p>
 * <pre>
 * {
 *   cluster_id: string,
 *   label: string,
 *   summary: { cluster_id, original_band: {min, max}, phases: [...] },
 *   trajectory: [ { ts, elapsed_s, phase, band_min, band_max, acu_observed,
 *                   cluster_status, db_conn?, db_cpu_pct?, ... }, ... ],
 *   params?: { range_min, range_max, warmed, drop_max,
 *              phase_timeout, settle_duration },
 *   meta?: { started_at, finished_at, region, host, image_tag, pi_enabled }
 * }
 * </pre>
 */
public final class LazyAcuReport {

    private static final String TEMPLATE = "/templates/lazy-acu-report.html";

    private final ObjectMapper om = new ObjectMapper();

    /** Back-compat overload — no params/meta. Older call-sites and tests stay unchanged. */
    public Path write(Path runDir, String clusterId, String label) throws IOException {
        return write(runDir, clusterId, label, null, null);
    }

    public Path write(Path runDir, String clusterId, String label,
                      Map<String, Object> params, Map<String, Object> meta) throws IOException {
        JsonNode summary = om.readTree(Files.readString(runDir.resolve("lazy-acu-summary.json")));
        ArrayNode trajectory = readTrajectory(runDir.resolve("lazy-acu-trajectory.csv"));

        ObjectNode root = om.createObjectNode();
        root.put("cluster_id", clusterId);
        root.put("label", label);
        root.set("summary", summary);
        root.set("trajectory", trajectory);
        if (params != null) root.set("params", om.valueToTree(params));
        if (meta != null) root.set("meta", om.valueToTree(deriveMetaWithPiInferred(meta, trajectory)));
        String runDataJson = om.writeValueAsString(root).replace("</", "<\\/");

        Map<String, String> subs = new HashMap<>();
        subs.put("RUN_DATA_JSON", runDataJson);
        subs.put("LABEL", label);
        String html = Templates.loadAndSubstitute(TEMPLATE, subs);

        Path target = runDir.resolve("lazy-acu-report.html");
        Files.writeString(target, html);
        return target;
    }

    /** If pi_enabled isn't explicitly set, infer it from whether DBLoad ever produced data. */
    private static Map<String, Object> deriveMetaWithPiInferred(Map<String, Object> meta, ArrayNode trajectory) {
        if (meta.containsKey("pi_enabled")) return meta;
        boolean piSeen = false;
        for (int i = 0; i < trajectory.size(); i++) {
            JsonNode row = trajectory.get(i);
            if (row.has("db_load") && !row.get("db_load").isNull()) {
                piSeen = true;
                break;
            }
        }
        Map<String, Object> withPi = new HashMap<>(meta);
        withPi.put("pi_enabled", piSeen);
        return withPi;
    }

    /**
     * Read the per-poll trajectory CSV into an array of row-objects whose keys
     * match what the report template expects. The header row is parsed
     * by-name so older or future schemas with different column orders
     * (e.g. CSVs that still carry the deprecated {@code active_transactions}
     * column) round-trip correctly without misaligning {@code commit_latency_ms}.
     */
    private ArrayNode readTrajectory(Path csv) throws IOException {
        ArrayNode out = om.createArrayNode();
        if (!Files.exists(csv)) return out;
        List<String> lines = Files.readAllLines(csv);
        if (lines.size() < 2) return out;
        // Map header names to indices.
        String[] headers = lines.get(0).split(",", -1);
        java.util.Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < headers.length; i++) idx.put(headers[i].trim(), i);
        for (int i = 1; i < lines.size(); i++) {
            String[] p = lines.get(i).split(",", -1);
            if (p.length < 7) continue;
            ObjectNode row = out.addObject();
            row.put("ts", col(p, idx, "ts"));
            putLong(row, "elapsed_s", col(p, idx, "elapsed_s"));
            row.put("phase", col(p, idx, "phase"));
            putDouble(row, "band_min", col(p, idx, "band_min"));
            putDouble(row, "band_max", col(p, idx, "band_max"));
            putDouble(row, "acu_observed", col(p, idx, "acu_observed"));
            row.put("cluster_status", col(p, idx, "cluster_status"));
            putDouble(row, "db_conn", col(p, idx, "db_conn"));
            putDouble(row, "db_cpu_pct", col(p, idx, "db_cpu_pct"));
            putDouble(row, "db_freeable_memory_mb", col(p, idx, "db_freeable_memory_mb"));
            putDouble(row, "db_load", col(p, idx, "db_load"));
            putDouble(row, "commit_latency_ms", col(p, idx, "db_commit_latency_ms"));
        }
        return out;
    }

    private static String col(String[] row, java.util.Map<String, Integer> idx, String name) {
        Integer i = idx.get(name);
        return (i == null || i >= row.length) ? "" : row[i];
    }

    private static void putLong(ObjectNode obj, String key, String s) {
        if (s == null || s.isEmpty()) { obj.putNull(key); return; }
        try { obj.put(key, Long.parseLong(s)); }
        catch (NumberFormatException e) { obj.putNull(key); }
    }

    private static void putDouble(ObjectNode obj, String key, String s) {
        if (s == null || s.isEmpty()) { obj.putNull(key); return; }
        try { obj.put(key, Double.parseDouble(s)); }
        catch (NumberFormatException e) { obj.putNull(key); }
    }
}
