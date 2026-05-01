package com.aurorawarmup.config;

import com.aurorawarmup.sql.SqlSource;
import com.aurorawarmup.warmup.WarmupParams;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Validated bag of {@code run} subcommand parameters. */
public record RunConfig(
        String jdbcUrl,
        String jdbcUser,
        String jdbcPass,
        String wrapperPluginsCsv,
        Map<String, String> wrapperProps,
        boolean unsafeJdbcDriver,
        String clusterId,
        String awsRegion,
        double acuMin,
        double acuMax,
        Path sqlFile,
        String sqlInline,
        boolean unsafeWrite,
        WarmupParams warmupParams,
        Path outputDir,
        String runLabel,
        int metricsPort
) {
    public RunConfig {
        if (jdbcUrl == null || jdbcUrl.isBlank()) throw new ConfigException("--jdbc-url is required");
        if (jdbcUser == null || jdbcUser.isBlank()) throw new ConfigException("--jdbc-user is required");
        if (clusterId == null || clusterId.isBlank()) throw new ConfigException("--rds-cluster-id is required");
        if (acuMin <= 0) throw new ConfigException("--acu-min must be > 0");
        if (acuMax < acuMin) throw new ConfigException("--acu-max must be >= --acu-min");
        boolean fileSet = sqlFile != null;
        boolean inlineSet = sqlInline != null && !sqlInline.isBlank();
        if (fileSet && inlineSet) throw new ConfigException("--sql-file and --sql-inline are mutually exclusive");
        if (!fileSet && !inlineSet) throw new ConfigException("either --sql-file or --sql-inline is required");
    }

    public SqlSource resolveSql() {
        return sqlFile != null ? SqlSource.fromFile(sqlFile) : SqlSource.fromInline(sqlInline);
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private String jdbcUrl, jdbcUser, jdbcPass = "";
        private String wrapperPluginsCsv;
        private Map<String, String> wrapperProps = new LinkedHashMap<>();
        private boolean unsafeJdbcDriver;
        private String clusterId, awsRegion = "us-west-2";
        private double acuMin = 0.5, acuMax = 32.0;
        private Path sqlFile;
        private String sqlInline;
        private boolean unsafeWrite;
        private WarmupParams warmupParams = WarmupParams.defaults();
        private Path outputDir = Path.of("./results");
        private String runLabel;
        private int metricsPort;

        public Builder jdbcUrl(String s) { this.jdbcUrl = s; return this; }
        public Builder jdbcUser(String s) { this.jdbcUser = s; return this; }
        public Builder jdbcPass(String s) { this.jdbcPass = s; return this; }
        public Builder wrapperPluginsCsv(String s) { this.wrapperPluginsCsv = s; return this; }
        public Builder wrapperProps(Map<String, String> m) { this.wrapperProps = m; return this; }
        public Builder unsafeJdbcDriver(boolean b) { this.unsafeJdbcDriver = b; return this; }
        public Builder clusterId(String s) { this.clusterId = s; return this; }
        public Builder awsRegion(String s) { this.awsRegion = s; return this; }
        public Builder acuMin(double v) { this.acuMin = v; return this; }
        public Builder acuMax(double v) { this.acuMax = v; return this; }
        public Builder sqlFile(Path p) { this.sqlFile = p; return this; }
        public Builder sqlInline(String s) { this.sqlInline = s; return this; }
        public Builder unsafeWrite(boolean b) { this.unsafeWrite = b; return this; }
        public Builder warmupParams(WarmupParams p) { this.warmupParams = p; return this; }
        public Builder outputDir(Path p) { this.outputDir = p; return this; }
        public Builder runLabel(String s) { this.runLabel = s; return this; }
        public Builder metricsPort(int p) { this.metricsPort = p; return this; }

        public RunConfig build() {
            return new RunConfig(jdbcUrl, jdbcUser, jdbcPass, wrapperPluginsCsv, wrapperProps,
                    unsafeJdbcDriver, clusterId, awsRegion, acuMin, acuMax,
                    sqlFile, sqlInline, unsafeWrite, warmupParams,
                    outputDir, runLabel, metricsPort);
        }
    }
}
