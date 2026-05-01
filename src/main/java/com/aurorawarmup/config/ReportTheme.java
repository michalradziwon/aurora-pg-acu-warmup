package com.aurorawarmup.config;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

public enum ReportTheme {
    DEFAULT,
    COLORADO,
    TERMINAL,
    SWISS,
    BLUEPRINT,
    ALL;

    public static Set<ReportTheme> concreteThemes() {
        return EnumSet.of(DEFAULT, COLORADO, TERMINAL, SWISS, BLUEPRINT);
    }

    public static ReportTheme fromString(String raw) {
        if (raw == null) return DEFAULT;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return DEFAULT;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (ReportTheme t : values()) {
            if (t.name().toLowerCase(Locale.ROOT).equals(lower)) return t;
        }
        String valid = Arrays.stream(values())
                .map(t -> t.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(", "));
        throw new ConfigException("Unknown report theme '" + raw + "'. Valid options: " + valid);
    }

    public String asKey() { return name().toLowerCase(Locale.ROOT); }
}
