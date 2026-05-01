package com.aurorawarmup.it;

import com.aurorawarmup.aws.AcuConfig;
import com.aurorawarmup.aws.RdsClientImpl;
import com.aurorawarmup.aws.RdsEvent;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.rds.RdsClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IT for {@link RdsClientImpl} via a JDK {@link HttpServer} that hand-rolls
 * RDS Aurora API XML responses. LocalStack's free tier doesn't cover the
 * Aurora-specific {@code ServerlessV2ScalingConfiguration} fields cleanly,
 * so we mock the wire protocol directly. Lifted verbatim from amq-hammer.
 */
class RdsHttpMockIT {

    private HttpServer server;
    private RdsClient sdk;
    private final AtomicReference<String> lastRequestBody = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();

        sdk = RdsClient.builder()
                .endpointOverride(URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .region(Region.US_WEST_2)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .build();
    }

    @AfterEach
    void tearDown() {
        if (sdk != null) sdk.close();
        if (server != null) server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        lastRequestBody.set(body);
        String action = extractAction(body);
        String response = switch (action) {
            case "DescribeDBClusters" -> """
                <?xml version="1.0" encoding="UTF-8"?>
                <DescribeDBClustersResponse xmlns="http://rds.amazonaws.com/doc/2014-10-31/">
                  <DescribeDBClustersResult>
                    <DBClusters>
                      <DBCluster>
                        <DBClusterIdentifier>cluster-1</DBClusterIdentifier>
                        <ServerlessV2ScalingConfiguration>
                          <MinCapacity>1.0</MinCapacity>
                          <MaxCapacity>8.0</MaxCapacity>
                        </ServerlessV2ScalingConfiguration>
                      </DBCluster>
                    </DBClusters>
                  </DescribeDBClustersResult>
                  <ResponseMetadata><RequestId>abc123</RequestId></ResponseMetadata>
                </DescribeDBClustersResponse>
                """;
            case "ModifyDBCluster" -> """
                <?xml version="1.0" encoding="UTF-8"?>
                <ModifyDBClusterResponse xmlns="http://rds.amazonaws.com/doc/2014-10-31/">
                  <ModifyDBClusterResult>
                    <DBCluster>
                      <DBClusterIdentifier>cluster-1</DBClusterIdentifier>
                      <ServerlessV2ScalingConfiguration>
                        <MinCapacity>2.0</MinCapacity>
                        <MaxCapacity>16.0</MaxCapacity>
                      </ServerlessV2ScalingConfiguration>
                    </DBCluster>
                  </ModifyDBClusterResult>
                  <ResponseMetadata><RequestId>def456</RequestId></ResponseMetadata>
                </ModifyDBClusterResponse>
                """;
            case "DescribeEvents" -> """
                <?xml version="1.0" encoding="UTF-8"?>
                <DescribeEventsResponse xmlns="http://rds.amazonaws.com/doc/2014-10-31/">
                  <DescribeEventsResult>
                    <Events>
                      <Event>
                        <Date>2026-04-23T14:30:12.000Z</Date>
                        <EventCategories><EventCategory>failover</EventCategory></EventCategories>
                        <Message>DB cluster failover completed</Message>
                        <SourceIdentifier>cluster-1</SourceIdentifier>
                        <SourceType>db-cluster</SourceType>
                      </Event>
                    </Events>
                  </DescribeEventsResult>
                  <ResponseMetadata><RequestId>ghi789</RequestId></ResponseMetadata>
                </DescribeEventsResponse>
                """;
            default -> """
                <?xml version="1.0" encoding="UTF-8"?>
                <ErrorResponse xmlns="http://rds.amazonaws.com/doc/2014-10-31/">
                  <Error>
                    <Type>Sender</Type>
                    <Code>InvalidAction</Code>
                    <Message>Unknown action: %s</Message>
                  </Error>
                </ErrorResponse>
                """.formatted(action);
        };
        byte[] respBytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/xml");
        exchange.sendResponseHeaders(200, respBytes.length);
        exchange.getResponseBody().write(respBytes);
        exchange.close();
    }

    private static String extractAction(String body) {
        for (String kv : body.split("&")) {
            if (kv.startsWith("Action=")) return kv.substring("Action=".length());
        }
        return "";
    }

    @Test
    void describeClusterParsesServerlessV2ScalingConfig() {
        AcuConfig cfg = new RdsClientImpl(sdk).describeCluster("cluster-1");
        assertThat(cfg.min()).isEqualTo(1.0);
        assertThat(cfg.max()).isEqualTo(8.0);
        assertThat(lastRequestBody.get()).contains("Action=DescribeDBClusters")
                                          .contains("DBClusterIdentifier=cluster-1");
    }

    @Test
    void modifyClusterSendsNewCapacityAndApplyImmediately() {
        new RdsClientImpl(sdk).modifyCluster("cluster-1", 2.0, 16.0);
        String body = lastRequestBody.get();
        assertThat(body).contains("Action=ModifyDBCluster")
                        .contains("DBClusterIdentifier=cluster-1")
                        .contains("ServerlessV2ScalingConfiguration.MinCapacity=2.0")
                        .contains("ServerlessV2ScalingConfiguration.MaxCapacity=16.0")
                        .contains("ApplyImmediately=true");
    }

    @Test
    void describeRecentEventsReturnsFailoverEvent() {
        List<RdsEvent> events = new RdsClientImpl(sdk)
                .describeRecentEvents("cluster-1", Duration.ofMinutes(15), List.of("failover"));
        assertThat(events).hasSize(1);
        assertThat(events.get(0).category()).isEqualTo("failover");
        assertThat(events.get(0).message()).contains("failover completed");

        String body = lastRequestBody.get();
        assertThat(body).contains("Action=DescribeEvents")
                        .contains("SourceIdentifier=cluster-1")
                        .contains("SourceType=db-cluster")
                        .contains("EventCategories.EventCategory.1=failover")
                        .contains("Duration=15");
    }
}
