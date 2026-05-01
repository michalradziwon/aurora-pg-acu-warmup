package com.aurorawarmup.config;

/**
 * Resolves the report theme from layered sources.
 *
 * <p>Precedence (highest first):</p>
 * <ol>
 *   <li>{@code --report-theme} CLI flag</li>
 *   <li>{@code AURORA_PG_WARMUP_REPORT_THEME} environment variable</li>
 *   <li>{@code report.theme} key in the sweep YAML</li>
 *   <li>Default: {@link ReportTheme#DEFAULT}</li>
 * </ol>
 */
public final class ReportThemeResolver {

    public static final String ENV_VAR = "AURORA_PG_WARMUP_REPORT_THEME";

    private ReportThemeResolver() {}

    public static ReportTheme resolve(String cliValue, String envValue, String sweepYamlValue) {
        if (isPresent(cliValue))        return ReportTheme.fromString(cliValue);
        if (isPresent(envValue))        return ReportTheme.fromString(envValue);
        if (isPresent(sweepYamlValue))  return ReportTheme.fromString(sweepYamlValue);
        return ReportTheme.DEFAULT;
    }

    public static ReportTheme resolveFromEnv(String cliValue, String sweepYamlValue) {
        return resolve(cliValue, System.getenv(ENV_VAR), sweepYamlValue);
    }

    private static boolean isPresent(String s) { return s != null && !s.isBlank(); }
}
