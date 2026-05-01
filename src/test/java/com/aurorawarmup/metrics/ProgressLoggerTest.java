package com.aurorawarmup.metrics;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ProgressLoggerTest {

    private ListAppender<ILoggingEvent> appender;
    private Logger plLogger;

    @BeforeEach
    void attach() {
        plLogger = (Logger) LoggerFactory.getLogger(ProgressLogger.class);
        appender = new ListAppender<>();
        appender.start();
        plLogger.addAppender(appender);
    }

    @AfterEach
    void detach() { plLogger.detachAppender(appender); }

    private static Sample sample(String clusterStatus) {
        return new Sample(
                Instant.parse("2026-04-27T12:00:00Z"), 0L, "LAZY_WARMUP",
                4.0, 1.0, 8.0,
                null, null, null, null,
                0, 0,
                0L, 0L, 0L,
                0.0, 0L, 0L, 0L,
                0.0, 0L, 0.0,
                clusterStatus);
    }

    @Test
    void logsClusterStatusWhenPresent() {
        new ProgressLogger().maybeLog(sample("modifying"));
        assertThat(appender.list).anyMatch(e ->
                e.getLevel() == Level.INFO &&
                e.getFormattedMessage().contains("cluster_status=modifying"));
    }

    @Test
    void logsQuestionMarkWhenStatusNull() {
        new ProgressLogger().maybeLog(sample(null));
        assertThat(appender.list).anyMatch(e ->
                e.getLevel() == Level.INFO &&
                e.getFormattedMessage().contains("cluster_status=?"));
    }
}
