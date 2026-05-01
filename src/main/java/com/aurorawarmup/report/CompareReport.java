package com.aurorawarmup.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Renders a multi-run compare HTML across a list of run dirs. */
public class CompareReport {

    private static final String TEMPLATE = "/templates/report-compare.html";
    private static final String UPLOT_JS = "/uplot/uPlot.iife.min.js";
    private static final String UPLOT_CSS = "/uplot/uPlot.min.css";

    private final ObjectMapper om = new ObjectMapper();
    private final RunDataBuilder builder = new RunDataBuilder();

    public Path write(List<Path> runDirs, List<String> labelBy, Path outputHtml) throws IOException {
        return write(runDirs, labelBy, outputHtml, null);
    }

    public Path write(List<Path> runDirs, List<String> labelBy, Path outputHtml, String sweepConfigName)
            throws IOException {
        List<JsonNode> summaries = new ArrayList<>();
        for (Path d : runDirs) summaries.add(om.readTree(Files.readString(d.resolve("summary.json"))));
        List<String> labels = LabelAutoDetector.autoDetect(summaries,
                labelBy == null ? List.of() : labelBy);

        String runDataJson = builder.buildJson(runDirs, labels, summaries, sweepConfigName);
        String html = Templates.loadAndSubstitute(TEMPLATE, Map.of(
                "UPLOT_JS", Templates.load(UPLOT_JS),
                "UPLOT_CSS", Templates.load(UPLOT_CSS),
                "RUN_DATA_JSON", runDataJson));

        Path parent = outputHtml.getParent() == null ? Path.of(".") : outputHtml.getParent();
        Files.createDirectories(parent);
        Files.writeString(outputHtml, html);
        return outputHtml;
    }
}
