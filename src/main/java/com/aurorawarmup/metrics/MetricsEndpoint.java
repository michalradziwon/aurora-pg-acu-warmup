package com.aurorawarmup.metrics;

import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * Tiny HTTP endpoint that exposes the latest {@link Sample} as Prometheus text
 * format at {@code /metrics}. Backed by the JDK's built-in HttpServer — no
 * external dependency.
 */
public class MetricsEndpoint {

    private static final Logger LOG = LoggerFactory.getLogger(MetricsEndpoint.class);
    private static final String PREFIX = "aurora_pg_warmup_";

    private final MetricsCollector collector;
    private HttpServer server;
    private int actualPort;

    public MetricsEndpoint(MetricsCollector collector) { this.collector = collector; }

    public void start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 0);
        actualPort = server.getAddress().getPort();
        server.createContext("/metrics", exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1); exchange.close(); return;
            }
            byte[] body = renderPrometheus().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/", exchange -> {
            byte[] body = "aurora-pg-warmup — metrics at /metrics\n".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.setExecutor(null);
        server.start();
        LOG.info("metrics endpoint listening on port {}", actualPort);
    }

    public int getPort() { return actualPort; }

    public void stop() {
        if (server != null) { server.stop(0); server = null; }
    }

    private String renderPrometheus() {
        Sample s = collector.getLatestSample();
        StringBuilder sb = new StringBuilder(1024);
        if (s == null) { sb.append("# aurora-pg-warmup: no sample yet\n"); return sb.toString(); }
        String phase = escape(s.phase());

        metric(sb, PREFIX + "queries_completed_total", "counter",
                "Total queries successfully completed", s.queriesCompleted(), phase);
        metric(sb, PREFIX + "queries_failed_total", "counter",
                "Total queries that failed", s.queriesFailed(), phase);
        metric(sb, PREFIX + "failover_recovered_total", "counter",
                "Wrapper failover-success exceptions caught (transparent reconnects)",
                s.failoverRecovered(), phase);
        metric(sb, PREFIX + "query_throughput_persec", "gauge",
                "Queries completed per second over last sample window",
                s.queryThroughputPerSec(), phase);
        metric(sb, PREFIX + "query_latency_p50_ms", "gauge",
                "Query latency p50 (ms) over last sample window", s.queryLatencyP50Ms(), phase);
        metric(sb, PREFIX + "query_latency_p95_ms", "gauge",
                "Query latency p95 (ms)", s.queryLatencyP95Ms(), phase);
        metric(sb, PREFIX + "query_latency_p99_ms", "gauge",
                "Query latency p99 (ms)", s.queryLatencyP99Ms(), phase);
        metric(sb, PREFIX + "target_sessions", "gauge",
                "Pool target session count", s.targetSessions(), phase);
        metric(sb, PREFIX + "active_sessions", "gauge",
                "Pool active worker count", s.activeSessions(), phase);
        metric(sb, PREFIX + "runner_heap_pct", "gauge",
                "Test runner JVM heap utilization (used/max, 0..1)", s.runnerHeapPct(), phase);
        metric(sb, PREFIX + "runner_heap_mb", "gauge",
                "Test runner JVM heap used (MB)", s.runnerHeapMb(), phase);
        metric(sb, PREFIX + "runner_cpu_pct", "gauge",
                "Test runner process CPU load (0..1)", s.runnerCpuPct(), phase);
        if (s.acuCurrent() != null)
            metric(sb, PREFIX + "acu_current", "gauge",
                    "Aurora ServerlessDatabaseCapacity from CloudWatch", s.acuCurrent(), phase);
        if (s.dbConnections() != null)
            metric(sb, PREFIX + "db_connections", "gauge",
                    "DatabaseConnections from CloudWatch", s.dbConnections(), phase);
        if (s.dbCpuPct() != null)
            metric(sb, PREFIX + "db_cpu_pct", "gauge",
                    "Aurora CPUUtilization from CloudWatch (0..100)", s.dbCpuPct(), phase);
        if (s.dbFreeableMemoryMb() != null)
            metric(sb, PREFIX + "db_freeable_memory_mb", "gauge",
                    "Aurora FreeableMemory from CloudWatch (MB)", s.dbFreeableMemoryMb(), phase);
        if (s.dbCommitLatencyMs() != null)
            metric(sb, PREFIX + "db_commit_latency_ms", "gauge",
                    "Aurora CommitLatency from CloudWatch (ms)", s.dbCommitLatencyMs(), phase);
        sb.append(PREFIX).append("elapsed_ms{phase=\"").append(phase).append("\"} ")
          .append(s.elapsedMs()).append('\n');
        return sb.toString();
    }

    private static void metric(StringBuilder sb, String name, String type, String help, Number value, String phase) {
        sb.append("# HELP ").append(name).append(' ').append(help).append('\n');
        sb.append("# TYPE ").append(name).append(' ').append(type).append('\n');
        sb.append(name).append("{phase=\"").append(phase).append("\"} ").append(value).append('\n');
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
