package com.aurorawarmup.prep;

import com.aurorawarmup.aws.AcuConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Crash-recovery sidecar: on run start, the {@link com.aurorawarmup.cli.RunCommand}
 * writes the cluster's pre-run Min/Max ACU band to {@code <output-dir>/.band}. On
 * clean exit (after restoreBand fires), the sidecar is removed.
 *
 * <p>If a previous run was killed via {@code SIGKILL} (no shutdown hook fired)
 * the sidecar will still be present on the next invocation; passing
 * {@code --restore-band-on-startup} reads it and calls {@code prep.restoreBand}
 * before the new run touches the cluster.</p>
 *
 * <p>JSON format (single line, no nesting):</p>
 *
 * <pre>{"cluster_id":"my-cluster","min":0.5,"max":16.0}</pre>
 */
public final class BandSidecar {

    private static final Logger LOG = LoggerFactory.getLogger(BandSidecar.class);
    private static final ObjectMapper OM = new ObjectMapper();

    private BandSidecar() {}

    public record Stored(String clusterId, AcuConfig band) {}

    public static void write(Path sidecarPath, String clusterId, AcuConfig band) throws IOException {
        if (sidecarPath.getParent() != null) Files.createDirectories(sidecarPath.getParent());
        ObjectNode root = OM.createObjectNode();
        root.put("cluster_id", clusterId);
        root.put("min", band.min());
        root.put("max", band.max());
        Files.writeString(sidecarPath, root.toString());
    }

    public static Optional<Stored> read(Path sidecarPath) {
        if (!Files.exists(sidecarPath)) return Optional.empty();
        try {
            JsonNode root = OM.readTree(Files.readString(sidecarPath));
            JsonNode cid = root.get("cluster_id");
            JsonNode mn = root.get("min");
            JsonNode mx = root.get("max");
            if (cid == null || mn == null || mx == null) {
                LOG.warn("malformed .band sidecar at {}: missing required fields", sidecarPath);
                return Optional.empty();
            }
            return Optional.of(new Stored(cid.asText(), new AcuConfig(mn.asDouble(), mx.asDouble())));
        } catch (IOException | RuntimeException e) {
            LOG.warn("failed to parse .band sidecar at {}: {}", sidecarPath, e.getMessage());
            return Optional.empty();
        }
    }

    public static void delete(Path sidecarPath) {
        try { Files.deleteIfExists(sidecarPath); }
        catch (IOException e) { LOG.warn("failed to delete .band sidecar at {}: {}", sidecarPath, e.getMessage()); }
    }
}
