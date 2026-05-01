package com.aurorawarmup.it;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end test that runs the built aurora-pg-warmup Docker image (the same one
 * that ships to the bastion) against a Testcontainers Postgres + mock RDS + mock
 * CloudWatch. Catches runtime issues that unit/IT tests miss because they run in
 * the full local JDK instead of the jlink-stripped runtime — e.g. a missing
 * module that surfaces only as {@code NoClassDefFoundError}.
 *
 * <p>Guarded by {@code -Ddocker.e2e=true} since the image build + container
 * startup adds ~2–3 minutes to the suite.</p>
 */
@EnabledIfSystemProperty(named = "docker.e2e", matches = "true")
class DockerRunE2EIT {

    static Network network;
    static PostgreSQLContainer<?> pg;
    static HttpServer rdsMock;
    static HttpServer cwMock;
    static String imageTag;

    @BeforeAll
    static void setup() throws Exception {
        network = Network.newNetwork();

        pg = new PostgreSQLContainer<>("postgres:16-alpine")
                .withNetwork(network)
                .withNetworkAliases("pg")
                .withDatabaseName("warmup")
                .withUsername("warmup")
                .withPassword("warmup")
                .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(60)));
        pg.start();

        rdsMock = HttpServer.create(new InetSocketAddress("0.0.0.0", 0), 0);
        rdsMock.createContext("/", DockerRunE2EIT::handleRds);
        rdsMock.start();

        cwMock = HttpServer.create(new InetSocketAddress("0.0.0.0", 0), 0);
        cwMock.createContext("/", DockerRunE2EIT::handleCloudWatch);
        cwMock.start();

        // Container-to-host networking: instead of Testcontainers.exposeHostPorts()
        // (which spins up an SSH-tunnel sidecar — flaky/broken on Colima), we add
        // host.docker.internal -> host-gateway via --add-host on the app container
        // itself. The Docker daemon (20.10+, including Colima's) recognizes the
        // "host-gateway" magic value and rewrites it to the host's bridge IP.

        // Build the production image from the current repository state.
        imageTag = new ImageFromDockerfile("aurora-pg-warmup-e2e", false)
                .withFileFromPath(".", Paths.get("").toAbsolutePath())
                .get();
    }

    @AfterAll
    static void tearDown() {
        if (pg != null) pg.stop();
        if (rdsMock != null) rdsMock.stop(0);
        if (cwMock != null) cwMock.stop(0);
        if (network != null) network.close();
    }

    @Test
    void runInDockerCompletesAndEmitsProgressLogs() {
        int rdsPort = rdsMock.getAddress().getPort();
        int cwPort = cwMock.getAddress().getPort();

        try (GenericContainer<?> app = new GenericContainer<>(imageTag)
                .withNetwork(network)
                .withExtraHost("host.docker.internal", "host-gateway")
                .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("docker-e2e")))
                .withEnv("AWS_ENDPOINT_URL_RDS", "http://host.docker.internal:" + rdsPort)
                .withEnv("AWS_ENDPOINT_URL_CLOUDWATCH", "http://host.docker.internal:" + cwPort)
                .withEnv("AWS_ACCESS_KEY_ID", "test")
                .withEnv("AWS_SECRET_ACCESS_KEY", "test")
                .withEnv("AWS_REGION", "us-west-2")
                .withCommand("run",
                        "--jdbc-url", "jdbc:aws-wrapper:postgresql://pg:5432/warmup",
                        "--jdbc-user", "warmup", "--jdbc-pass", "warmup",
                        "--wrapper-plugins", "",
                        "--rds-cluster-id", "test-cluster",
                        "--acu-min", "1", "--acu-max", "8",
                        "--sql-inline", "SELECT 1",
                        // Keep the run short — small step durations + low max sessions
                        "--warmup-step-duration", "2s",
                        "--warmup-cw-poll-interval", "500ms",
                        "--warmup-max-sessions", "4",
                        "--max-converge-tolerance", "10",   // very loose so it converges fast
                        "--max-converge-samples", "1",
                        "--drop-tolerance", "10",
                        "--drop-samples", "1",
                        "--prep-timeout", "5s",
                        "--cooldown-timeout", "5s",
                        "--drop-buffer", "1s",
                        "--output-dir", "/results")
                .waitingFor(Wait.forLogMessage(".*run complete;.*", 1)
                        .withStartupTimeout(Duration.ofMinutes(3)))) {

            app.start();
            String logs = app.getLogs();

            assertThat(logs)
                    .as("preflight reachable through the wrapper")
                    .contains("preflight: JDBC reachable");
            assertThat(logs)
                    .as("metrics collector started log proves the scheduler launched")
                    .contains("metrics collector started");
            assertThat(logs)
                    .as("at least one ProgressLogger [t+Xs] line")
                    .containsPattern("\\[t\\+\\d+s\\] phase=\\S+");
            assertThat(logs)
                    .as("no NoClassDefFoundError (catches a missing jlink module)")
                    .doesNotContain("NoClassDefFoundError");
            assertThat(logs)
                    .as("no LinkageError (catches class resolution failures the Throwable catch would hide)")
                    .doesNotContain("LinkageError");
            assertThat(logs)
                    .as("metrics collector stopped log includes samples > 0")
                    .containsPattern("metrics collector stopped \\(samples=[1-9]");
        }
    }

    private static void handleRds(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String action = extractAction(body);
        String resp = switch (action) {
            case "DescribeDBClusters" -> """
                    <DescribeDBClustersResponse xmlns="http://rds.amazonaws.com/doc/2014-10-31/">
                      <DescribeDBClustersResult>
                        <DBClusters>
                          <DBCluster>
                            <DBClusterIdentifier>test-cluster</DBClusterIdentifier>
                            <ServerlessV2ScalingConfiguration>
                              <MinCapacity>1.0</MinCapacity>
                              <MaxCapacity>8.0</MaxCapacity>
                            </ServerlessV2ScalingConfiguration>
                          </DBCluster>
                        </DBClusters>
                      </DescribeDBClustersResult>
                    </DescribeDBClustersResponse>""";
            case "ModifyDBCluster" -> """
                    <ModifyDBClusterResponse xmlns="http://rds.amazonaws.com/doc/2014-10-31/">
                      <ModifyDBClusterResult>
                        <DBCluster>
                          <DBClusterIdentifier>test-cluster</DBClusterIdentifier>
                          <ServerlessV2ScalingConfiguration>
                            <MinCapacity>1.0</MinCapacity>
                            <MaxCapacity>8.0</MaxCapacity>
                          </ServerlessV2ScalingConfiguration>
                        </DBCluster>
                      </ModifyDBClusterResult>
                    </ModifyDBClusterResponse>""";
            case "DescribeEvents" -> """
                    <DescribeEventsResponse xmlns="http://rds.amazonaws.com/doc/2014-10-31/">
                      <DescribeEventsResult><Events/></DescribeEventsResult>
                    </DescribeEventsResponse>""";
            default -> """
                    <ErrorResponse><Error><Code>Unknown</Code>
                    <Message>Unknown action: %s</Message></Error></ErrorResponse>""".formatted(action);
        };
        byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "text/xml");
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void handleCloudWatch(HttpExchange ex) throws IOException {
        ex.getRequestBody().readAllBytes();
        // Always return a single datapoint at acu=8 so warmup converges immediately
        String resp = """
                <GetMetricStatisticsResponse xmlns="http://monitoring.amazonaws.com/doc/2010-08-01/">
                  <GetMetricStatisticsResult>
                    <Datapoints>
                      <member>
                        <Timestamp>2026-04-23T14:30:00.000Z</Timestamp>
                        <Average>8.0</Average>
                        <Unit>Count</Unit>
                      </member>
                    </Datapoints>
                  </GetMetricStatisticsResult>
                </GetMetricStatisticsResponse>""";
        byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "text/xml");
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static String extractAction(String body) {
        for (String kv : body.split("&")) {
            if (kv.startsWith("Action=")) return kv.substring("Action=".length());
        }
        return "";
    }
}
