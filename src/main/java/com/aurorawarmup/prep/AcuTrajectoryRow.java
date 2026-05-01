package com.aurorawarmup.prep;

import java.time.Instant;

public record AcuTrajectoryRow(Instant timestamp, String phase, double actualAcu,
                               double configuredMin, double configuredMax) {}
