package com.aurorawarmup.metrics;

/**
 * One snapshot of CloudWatch-derived RDS/Aurora cluster metrics. All fields nullable —
 * a missing CW datapoint renders as empty in the CSV.
 */
public record DbReading(
        Double acu,
        Integer dbConnections,
        Double dbCpuPct,
        Double dbFreeableMemoryMb,
        Double dbCommitLatencyMs,
        Double dbLoadAvg
) {
    public static DbReading empty() {
        return new DbReading(null, null, null, null, null, null);
    }
}
