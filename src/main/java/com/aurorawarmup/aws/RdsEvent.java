package com.aurorawarmup.aws;

import java.time.Instant;

public record RdsEvent(Instant timestamp, String category, String message) {}
