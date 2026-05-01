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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders a comparison HTML over multiple lazy-acu-adjustment run dirs.
 *
 * <p>Two callable shapes:</p>
 * <ul>
 *   <li>{@link #write(List, List, Path)} — back-compat 3-arg form. Builds a
 *   minimal payload sufficient for the legacy template's expectations.</li>
 *   <li>{@link #write(List, List, Path, SweepContext)} — rich form used by
 *   {@link LazySweepRunner}. Carries cluster_id, axes, per-run params, and
 *   sweep-level timestamps so the redesigned template can render the
 *   parameter scatter, small-multiples grid, and ranked table.</li>
 * </ul>
 */
public final class LazyAcuCompareReport {

    private static final String TEMPLATE = "/templates/lazy-acu-compare.html";

    private final ObjectMapper om = new ObjectMapper();

    /**
     * Aggregate context not stored in the per-run summary/trajectory.
     *
     * @param clusterId    the cluster all runs were against
     * @param sweepId      stable identifier (often the parent dir name)
     * @param sweepLabel   human-readable label for the sweep
     * @param startedAt    when the sweep itself started
     * @param finishedAt   when the sweep itself finished
     * @param axes         primary-first list of {@code (axisName, distinct values)}
     * @param runParams    per-run varying-params map (parallel index to runDirs)
     */
    public record SweepContext(
            String clusterId,
            String sweepId,
            String sweepLabel,
            String startedAt,
            String finishedAt,
            List<Axis> axes,
            List<Map<String, Object>> runParams) {
        public record Axis(String name, List<Object> values) {}
    }

    /** Back-compat overload — no sweep context. */
    public Path write(List<Path> runDirs, List<String> labels, Path outputHtml) throws IOException {
        return write(runDirs, labels, outputHtml, null);
    }

    public Path write(List<Path> runDirs, List<String> labels, Path outputHtml,
                      SweepContext ctx) throws IOException {
        ArrayNode runs = om.createArrayNode();
        for (int i = 0; i < runDirs.size(); i++) {
            Path d = runDirs.get(i);
            ObjectNode r = runs.addObject();
            String label = i < labels.size() ? labels.get(i) : d.getFileName().toString();
            r.put("run_id", String.format("run-%02d", i + 1));
            r.put("label", label);
            JsonNode summary = om.readTree(Files.readString(d.resolve("lazy-acu-summary.json")));
            r.set("summary", summary);
            r.set("phases", summary.has("phases") ? summary.get("phases") : om.createArrayNode());
            ArrayNode trajectory = trajectoryRows(d.resolve("lazy-acu-trajectory.csv"));
            r.set("trajectory", trajectory);
            r.set("headline", computeHeadline(summary, trajectory, ctx));
            // Include params if available (parallel-index lookup).
            if (ctx != null && ctx.runParams() != null && i < ctx.runParams().size()) {
                Map<String, Object> p = ctx.runParams().get(i);
                r.set("params", om.valueToTree(canonicaliseParamKeys(p)));
            }
            // Started_at lives in the summary if present; otherwise omit.
            if (summary.has("started_at")) r.put("started_at", summary.get("started_at").asText());
        }

        ObjectNode root = om.createObjectNode();
        if (ctx != null) {
            root.put("sweep_id", ctx.sweepId());
            root.put("label", ctx.sweepLabel());
            root.put("cluster_id", ctx.clusterId());
            if (ctx.startedAt() != null) root.put("started_at", ctx.startedAt());
            if (ctx.finishedAt() != null) root.put("finished_at", ctx.finishedAt());
            ArrayNode axes = root.putArray("axes");
            for (SweepContext.Axis ax : ctx.axes()) {
                ObjectNode a = axes.addObject();
                a.put("name", canonicaliseKey(ax.name()));
                ArrayNode v = a.putArray("values");
                for (Object o : ax.values()) v.add(om.valueToTree(o));
            }
            root.put("shape", inferShape(ctx));
        }
        root.set("runs", runs);
        String runDataJson = om.writeValueAsString(root).replace("</", "<\\/");

        Map<String, String> subs = new HashMap<>();
        subs.put("RUN_DATA_JSON", runDataJson);
        subs.put("LABEL", ctx != null && ctx.sweepLabel() != null ? ctx.sweepLabel() : "lazy-sweep");
        String html = Templates.loadAndSubstitute(TEMPLATE, subs);

        Path parent = outputHtml.getParent() == null ? Path.of(".") : outputHtml.getParent();
        Files.createDirectories(parent);
        Files.writeString(outputHtml, html);
        return outputHtml;
    }

    /**
     * Compute headline numbers (t_to_warmed, t_to_floor, t_to_drop, settle_drift,
     * all_converged) from the per-run summary phases and trajectory.
     */
    private ObjectNode computeHeadline(JsonNode summary, ArrayNode trajectory, SweepContext ctx) {
        ObjectNode h = om.createObjectNode();
        long tWarmed = 0, tFloor = 0, tDrop = 0;
        boolean warmedConv = false, floorConv = false, dropConv = false;
        boolean allGatedConverged = true;
        if (summary.has("phases")) {
            for (JsonNode p : summary.get("phases")) {
                String name = p.path("phase").asText();
                long wall = p.path("wall_clock_s").asLong(0);
                boolean converged = p.path("converged").asBoolean(false);
                switch (name) {
                    case "LAZY_FLOOR" -> { tFloor = wall; floorConv = converged; if (!converged) allGatedConverged = false; }
                    case "LAZY_WARMUP" -> { tWarmed = wall; warmedConv = converged; if (!converged) allGatedConverged = false; }
                    case "LAZY_DROP" -> { tDrop = wall; dropConv = converged; if (!converged) allGatedConverged = false; }
                    default -> { /* SETTLE/RESTORE not gated */ }
                }
            }
        }
        // Settle drift = max abs deviation of acu from range_min during SETTLE.
        // We need range_min. Pull from trajectory's first SETTLE row's band_min as a proxy
        // (LAZY_SETTLE band is [range_min, range_max]).
        double rangeMin = Double.NaN;
        double drift = 0;
        for (JsonNode row : trajectory) {
            if (!"LAZY_SETTLE".equals(row.path("phase").asText())) continue;
            if (Double.isNaN(rangeMin)) rangeMin = row.path("band_min").asDouble(Double.NaN);
            JsonNode acu = row.get("acu_observed");
            if (acu == null || acu.isNull() || Double.isNaN(rangeMin)) continue;
            drift = Math.max(drift, Math.abs(acu.asDouble() - rangeMin));
        }
        h.put("t_to_warmed", tWarmed);
        h.put("t_to_floor", tFloor);
        h.put("t_to_drop", tDrop);
        h.put("settle_drift", Math.round(drift * 100.0) / 100.0);
        h.put("warmed_converged", warmedConv);
        h.put("floor_converged", floorConv);
        h.put("drop_converged", dropConv);
        h.put("all_converged", allGatedConverged);
        return h;
    }

    /** Distinguish param-scan from a repeated-runs distribution view. */
    private static String inferShape(SweepContext ctx) {
        if (ctx.axes() == null || ctx.axes().isEmpty()) return "repeated";
        for (SweepContext.Axis ax : ctx.axes()) {
            if (ax.values() != null && ax.values().size() > 1) return "param";
        }
        return "repeated";
    }

    /** Convert dash-style sweep keys (acu-drop-max) to underscore form for the JS. */
    private static String canonicaliseKey(String k) {
        return k == null ? null : k.replace('-', '_');
    }

    private static Map<String, Object> canonicaliseParamKeys(Map<String, Object> p) {
        if (p == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : p.entrySet()) {
            String k = canonicaliseKey(e.getKey());
            // Strip the acu_ prefix per the design's `paramKey` convention.
            if (k != null && k.startsWith("acu_")) k = k.substring(4);
            out.put(k, e.getValue());
        }
        return out;
    }

    /**
     * Read trajectory CSV into an array of row objects with the columns the
     * compare report needs. Compare doesn't need DB-side columns — those live
     * in the per-run report — so we keep this lean.
     */
    private ArrayNode trajectoryRows(Path csv) throws IOException {
        ArrayNode out = om.createArrayNode();
        if (!Files.exists(csv)) return out;
        List<String> lines = Files.readAllLines(csv);
        if (lines.size() < 2) return out;
        for (int i = 1; i < lines.size(); i++) {
            String[] p = lines.get(i).split(",", -1);
            if (p.length < 7) continue;
            ObjectNode r = out.addObject();
            try { r.put("elapsed_s", Long.parseLong(p[1])); } catch (NumberFormatException e) { r.putNull("elapsed_s"); }
            r.put("phase", p[2]);
            putDouble(r, "band_min", p[3]);
            putDouble(r, "band_max", p[4]);
            putDouble(r, "acu_observed", p[5]);
        }
        return out;
    }

    private static void putDouble(ObjectNode obj, String key, String s) {
        if (s == null || s.isEmpty()) { obj.putNull(key); return; }
        try { obj.put(key, Double.parseDouble(s)); }
        catch (NumberFormatException e) { obj.putNull(key); }
    }
}
