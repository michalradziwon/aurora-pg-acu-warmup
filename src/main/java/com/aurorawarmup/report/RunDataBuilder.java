package com.aurorawarmup.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * Builds the JSON payload injected into the report HTML templates as
 * {@code {{RUN_DATA_JSON}}}. The schema:
 *
 * <pre>
 * {
 *   "generated_at": "...",
 *   "tool": "aurora-pg-warmup v0.1.0",
 *   "sweep_config": "...",
 *   "runs": [{
 *     "id": "run-YYYYMMDD-HHMMSS",
 *     "label": "...",
 *     "summary": { ...full summary.json... },
 *     "timeseries": {
 *        "x":              [seconds since first row],
 *        "phase":          [string per row],
 *        "acu":            [Double|null per row],
 *        "targetSessions": [int per row],
 *        "activeSessions": [int per row],
 *        "queryThroughput":[double per row],
 *        "p50Ms": [...], "p95Ms": [...], "p99Ms": [...],
 *        "dbCpu":  [...],
 *        "dbConn": [...]
 *     }
 *   }]
 * }
 * </pre>
 */
public final class RunDataBuilder {

    public static final String TOOL_VERSION = "aurora-pg-warmup v0.1.0";

    private final ObjectMapper om = new ObjectMapper();

    public String buildJson(List<Path> runDirs, List<String> labels, List<JsonNode> summaries,
                            String sweepConfigName) throws IOException {
        ObjectNode root = om.createObjectNode();
        root.put("generated_at", Instant.now().toString());
        root.put("tool", TOOL_VERSION);
        root.put("sweep_config", sweepConfigName == null || sweepConfigName.isEmpty() ? "(ad-hoc)" : sweepConfigName);

        ArrayNode runsArr = root.putArray("runs");
        for (int i = 0; i < runDirs.size(); i++) {
            Path dir = runDirs.get(i);
            ObjectNode run = runsArr.addObject();
            run.put("id", dir.getFileName() == null ? ("run-" + (i + 1)) : dir.getFileName().toString());
            run.put("label", labels.get(i));
            run.set("summary", summaries.get(i));
            run.set("timeseries", buildTimeseries(dir.resolve("timeseries.csv")));
        }

        // Escape </ so values can't prematurely close the surrounding <script type="application/json">.
        return om.writeValueAsString(root).replace("</", "<\\/");
    }

    private ObjectNode buildTimeseries(Path csv) throws IOException {
        ObjectNode ts = om.createObjectNode();
        String[] keys = {"x", "phase", "acu", "targetSessions", "activeSessions",
                         "queryThroughput", "p50Ms", "p95Ms", "p99Ms", "dbCpu", "dbConn"};
        ArrayNode[] arrs = new ArrayNode[keys.length];
        for (int i = 0; i < keys.length; i++) arrs[i] = ts.putArray(keys[i]);
        if (!Files.exists(csv)) return ts;
        List<String> lines = Files.readAllLines(csv);
        if (lines.size() < 2) return ts;

        String[] header = lines.get(0).split(",");
        int cElapsed = idx(header, "elapsed_ms");
        int cPhase = idx(header, "phase");
        int cAcu = idx(header, "acu_current");
        int cTarget = idx(header, "target_sessions");
        int cActive = idx(header, "active_sessions");
        int cThr = idx(header, "query_throughput_persec");
        int cP50 = idx(header, "query_latency_p50_ms");
        int cP95 = idx(header, "query_latency_p95_ms");
        int cP99 = idx(header, "query_latency_p99_ms");
        int cDbCpu = idx(header, "db_cpu_pct");
        int cDbConn = idx(header, "db_connections");

        long startMs = -1;
        for (int i = 1; i < lines.size(); i++) {
            String[] p = splitPadded(lines.get(i), header.length);
            long elapsed = parseL(p[cElapsed], 0L);
            if (startMs < 0) startMs = elapsed;
            double xSec = (elapsed - startMs) / 1000.0;
            arrs[0].add(xSec);
            arrs[1].add(p[cPhase]);
            addOptDouble(arrs[2], p[cAcu]);
            arrs[3].add(parseL(p[cTarget], 0L));
            arrs[4].add(parseL(p[cActive], 0L));
            arrs[5].add(parseD(p[cThr]));
            arrs[6].add(parseL(p[cP50], 0L));
            arrs[7].add(parseL(p[cP95], 0L));
            arrs[8].add(parseL(p[cP99], 0L));
            addOptDouble(arrs[9], p[cDbCpu]);
            addOptDouble(arrs[10], p[cDbConn]);
        }
        return ts;
    }

    private static int idx(String[] header, String name) {
        for (int i = 0; i < header.length; i++) if (header[i].equals(name)) return i;
        throw new IllegalStateException("timeseries.csv missing column: " + name);
    }

    private static String[] splitPadded(String line, int width) {
        String[] parts = line.split(",", -1);
        if (parts.length >= width) return parts;
        String[] out = new String[width];
        System.arraycopy(parts, 0, out, 0, parts.length);
        for (int i = parts.length; i < width; i++) out[i] = "";
        return out;
    }

    private static void addOptDouble(ArrayNode arr, String s) {
        if (s == null || s.isEmpty()) { arr.addNull(); return; }
        try { arr.add(Double.parseDouble(s)); }
        catch (NumberFormatException e) { arr.addNull(); }
    }

    private static double parseD(String s) {
        if (s == null || s.isEmpty()) return 0.0;
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return 0.0; }
    }

    private static long parseL(String s, long fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try { return Long.parseLong(s); } catch (NumberFormatException e) {
            try { return (long) Double.parseDouble(s); } catch (NumberFormatException ee) { return fallback; }
        }
    }
}
