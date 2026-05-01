package com.aurorawarmup.report;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Loads classpath HTML/CSS/JS resources and substitutes {{TOKEN}} placeholders. */
public final class Templates {

    private Templates() {}

    public static String load(String classpathResource) {
        try (InputStream in = Templates.class.getResourceAsStream(classpathResource)) {
            if (in == null) throw new IllegalStateException("template not found: " + classpathResource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("failed to load " + classpathResource, e);
        }
    }

    public static String loadAndSubstitute(String classpathResource, Map<String, String> tokens) {
        String out = load(classpathResource);
        for (Map.Entry<String, String> e : tokens.entrySet()) {
            out = out.replace("{{" + e.getKey() + "}}", e.getValue());
        }
        return out;
    }
}
