package com.aurorawarmup.metrics;

import com.aurorawarmup.session.SessionWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class MetricsEndpointTest {

    @Test
    void servesPrometheusFormatAfterFirstSample(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        SessionWorker.Counters counters = new SessionWorker.Counters();
        MetricsCollector.Sources src = MetricsCollector.Sources.builder()
                .dbSampler(() -> new DbReading(2.5, 4, 30.0, 1024.0, 5.0, null))
                .acuConfig(1.0, 16.0)
                .counters(counters)
                .latencies(new LatencyHistogram())
                .targetSessions(() -> 4)
                .activeSessions(() -> 4)
                .build();

        try (MetricsCollector c = new MetricsCollector(csv, src,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), Duration.ofMillis(10))) {
            c.start("WARMUP_RAMP");
            counters.completed.set(500);
            Thread.sleep(60);

            MetricsEndpoint ep = new MetricsEndpoint(c);
            try {
                ep.start(0);
                int port = ep.getPort();
                HttpResponse<String> resp = HttpClient.newHttpClient().send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/metrics")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(resp.statusCode()).isEqualTo(200);
                String body = resp.body();
                assertThat(body)
                        .contains("aurora_pg_warmup_queries_completed_total")
                        .contains("aurora_pg_warmup_target_sessions")
                        .contains("aurora_pg_warmup_active_sessions")
                        .contains("aurora_pg_warmup_acu_current")
                        .contains("aurora_pg_warmup_db_connections")
                        .contains("phase=\"WARMUP_RAMP\"");
            } finally {
                ep.stop();
            }
        }
    }

    @Test
    void returns200WithStubBodyBeforeAnySample(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("ts.csv");
        MetricsCollector.Sources src = MetricsCollector.Sources.builder()
                .dbSampler(DbReading::empty)
                .acuConfig(1, 4)
                .counters(new SessionWorker.Counters())
                .latencies(new LatencyHistogram())
                .build();
        MetricsCollector dummy = new MetricsCollector(csv, src, Clock.systemUTC(), Duration.ofMinutes(1));
        MetricsEndpoint ep = new MetricsEndpoint(dummy);
        ep.start(0);
        try {
            HttpResponse<String> resp = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ep.getPort() + "/metrics")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).isEqualTo(200);
            assertThat(resp.body()).contains("no sample yet");
        } finally {
            ep.stop();
        }
    }
}
