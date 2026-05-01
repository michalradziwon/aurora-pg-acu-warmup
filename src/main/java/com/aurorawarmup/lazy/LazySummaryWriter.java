package com.aurorawarmup.lazy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Pretty-prints a {@link LazyAcuResult} to stdout and writes a machine-readable JSON file. */
public final class LazySummaryWriter {

    public void printTable(String clusterId, LazyAcuResult result, PrintStream out) {
        out.printf("lazy-acu-adjustment results (cluster=%s)%n", clusterId);
        out.printf("  original: [%s .. %s]    (restored on exit)%n%n",
                result.originalBand().min(), result.originalBand().max());
        out.printf("  %-16s %-22s %-12s %-12s %s%n",
                "phase", "band", "converged", "wall_clock", "");
        for (LazyAcuResult.PhaseRow p : result.phases()) {
            String tag = p.phase() == LazyPhase.LAZY_WARMUP ? "<-- headline" : "";
            String converged = p.phase() == LazyPhase.LAZY_SETTLE
                    ? "(observe)"
                    : (p.converged() ? "yes" : "NO");
            out.printf("  %-16s %-22s %-12s %-12s %s%n",
                    p.phase(),
                    String.format("[%s .. %s]", p.bandMin(), p.bandMax()),
                    converged,
                    p.wallClock().toSeconds() + "s",
                    tag);
        }
    }

    public void writeJson(String clusterId, LazyAcuResult result, Path target) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = mapper.createObjectNode();
        root.put("cluster_id", clusterId);
        ObjectNode original = root.putObject("original_band");
        original.put("min", result.originalBand().min());
        original.put("max", result.originalBand().max());
        ArrayNode phases = root.putArray("phases");
        for (LazyAcuResult.PhaseRow p : result.phases()) {
            ObjectNode pNode = phases.addObject();
            pNode.put("phase", p.phase().name());
            pNode.put("band_min", p.bandMin());
            pNode.put("band_max", p.bandMax());
            pNode.put("converged", p.converged());
            pNode.put("wall_clock_s", p.wallClock().toSeconds());
            if (p.finalAcu() != null) pNode.put("final_acu", p.finalAcu());
        }
        Files.writeString(target, mapper.writeValueAsString(root));
    }
}
