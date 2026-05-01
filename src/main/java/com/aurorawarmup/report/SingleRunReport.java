package com.aurorawarmup.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Renders {@code report.html} for one run dir. */
public class SingleRunReport {

    private static final String TEMPLATE = "/templates/report-single.html";
    private static final String UPLOT_JS = "/uplot/uPlot.iife.min.js";
    private static final String UPLOT_CSS = "/uplot/uPlot.min.css";

    private final ObjectMapper om = new ObjectMapper();
    private final RunDataBuilder builder = new RunDataBuilder();

    public Path write(Path runDir, String label) throws IOException {
        Path summaryJson = runDir.resolve("summary.json");
        JsonNode summary = om.readTree(Files.readString(summaryJson));
        String runDataJson = builder.buildJson(List.of(runDir), List.of(label), List.of(summary), null);

        String html = Templates.loadAndSubstitute(TEMPLATE, Map.of(
                "UPLOT_JS", Templates.load(UPLOT_JS),
                "UPLOT_CSS", Templates.load(UPLOT_CSS),
                "RUN_DATA_JSON", runDataJson));

        Path target = runDir.resolve("report.html");
        Files.writeString(target, html);
        return target;
    }
}
