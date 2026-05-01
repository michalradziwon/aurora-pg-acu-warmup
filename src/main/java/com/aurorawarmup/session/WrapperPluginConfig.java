package com.aurorawarmup.session;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configures the AWS Advanced JDBC Wrapper plugin chain and any plugin-specific
 * connection properties.
 *
 * <p>Defaults assume the target is Aurora — {@code failover2} for transparent
 * reconnect after a failover, {@code efm2} for enhanced failure monitoring.
 * For tests against a vanilla Postgres (Testcontainers), use {@link #empty()};
 * the failover plugin throws on a non-Aurora endpoint.</p>
 */
public final class WrapperPluginConfig {

    private final List<String> plugins;
    private final Map<String, String> extraProps;

    public WrapperPluginConfig(List<String> plugins, Map<String, String> extraProps) {
        this.plugins = List.copyOf(plugins);
        this.extraProps = Collections.unmodifiableMap(new LinkedHashMap<>(extraProps));
    }

    public static WrapperPluginConfig auroraDefaults() {
        return new WrapperPluginConfig(List.of("failover2", "efm2"), Map.of());
    }

    public static WrapperPluginConfig empty() {
        return new WrapperPluginConfig(List.of(), Map.of());
    }

    public static WrapperPluginConfig fromCsv(String csv) {
        if (csv == null || csv.isBlank()) return empty();
        List<String> out = new ArrayList<>();
        for (String token : csv.split(",")) {
            String t = token.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return new WrapperPluginConfig(out, Map.of());
    }

    public List<String> plugins() { return plugins; }

    public String pluginsAsCsv() { return String.join(",", plugins); }

    public Map<String, String> extraProps() { return extraProps; }

    public WrapperPluginConfig withProp(String key, String value) {
        Map<String, String> next = new LinkedHashMap<>(extraProps);
        next.put(key, value);
        return new WrapperPluginConfig(plugins, next);
    }

    /**
     * Returns a new config with {@code iam} added to the plugin chain (if not already
     * present) and the given {@code iamRegion} / {@code iamHost} props set. {@code iamHost}
     * is optional — when null, the wrapper falls back to the JDBC URL host.
     */
    public WrapperPluginConfig withIam(String iamRegion, String iamHost) {
        if (iamRegion == null || iamRegion.isBlank())
            throw new IllegalArgumentException("iamRegion required");
        List<String> nextPlugins;
        if (plugins.contains("iam")) {
            nextPlugins = plugins;
        } else {
            nextPlugins = new ArrayList<>(plugins);
            nextPlugins.add("iam");
        }
        Map<String, String> next = new LinkedHashMap<>(extraProps);
        next.put("iamRegion", iamRegion);
        if (iamHost != null && !iamHost.isBlank()) next.put("iamHost", iamHost);
        return new WrapperPluginConfig(nextPlugins, next);
    }
}
