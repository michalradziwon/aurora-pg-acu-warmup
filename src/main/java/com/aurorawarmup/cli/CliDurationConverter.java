package com.aurorawarmup.cli;

import picocli.CommandLine.ITypeConverter;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CliDurationConverter implements ITypeConverter<Duration> {

    // Order matters in the alternation: "ms" must precede "m" so the regex doesn't
    // greedily match the "m" first and leave a stranded "s".
    private static final Pattern P = Pattern.compile("^(\\d+)(ms|s|m|h)$");

    @Override
    public Duration convert(String value) {
        Matcher m = P.matcher(value.trim().toLowerCase());
        if (!m.matches()) throw new IllegalArgumentException("Duration: expected <n>ms|s|m|h, got '" + value + "'");
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2)) {
            case "ms" -> Duration.ofMillis(n);
            case "s" -> Duration.ofSeconds(n);
            case "m" -> Duration.ofMinutes(n);
            default -> Duration.ofHours(n);
        };
    }
}
