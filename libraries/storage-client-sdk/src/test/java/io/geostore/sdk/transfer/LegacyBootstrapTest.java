package io.geostore.sdk.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.geostore.sdk.StorageClient;
import io.geostore.sdk.auth.AccessTokenProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

class LegacyBootstrapTest {
    @Test
    void publicPutUsesLegacyDirectoryWithoutInventingAProbeBudget(@TempDir Path directory)
            throws Exception {
        var ssl = LoopbackTls.create(directory);
        var server = HttpsServer.create(
            new InetSocketAddress(
                "localhost",
                0
            ),
            0
        );
        var origin = URI.create("https://localhost:" + server.getAddress().getPort());
        var json = new ObjectMapper();
        var probes = new AtomicInteger();
        var revision = UUID.randomUUID();
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.createContext(
            "/",
            exchange -> {
                    try (exchange) {
                        var path = exchange.getRequestURI().getPath();
                        Map<String, ?> reply;
                        if (path.endsWith("/bootstrap")) {
                            reply =
                                    Map.of(
                                        "regions",
                                        List.of(Map.of(
                                            "id",
                                            "A",
                                            "endpoint",
                                            origin
                                        )),
                                        "recommendedRegion",
                                        "A",
                                        "fallbackRegion",
                                        "A",
                                        "freshnessMs",
                                        60000,
                                        "minProbePauseMs",
                                        1000,
                                        "probeBytes",
                                        65536
                                    );
                        } else if (path.endsWith("/object")) {
                            exchange.getRequestBody().readAllBytes();
                            reply =
                                    Map.of(
                                        "status",
                                        "SUCCEEDED",
                                        "operationId",
                                        exchange.getRequestHeaders().getFirst("X-Operation-Id"),
                                        "revisionId",
                                        revision,
                                        "representationId",
                                        revision
                                    );
                        } else {
                            probes.incrementAndGet();
                            exchange.sendResponseHeaders(
                                204,
                                -1
                            );
                            return;
                        }
                        var bytes = json.writeValueAsBytes(reply);
                        exchange.sendResponseHeaders(
                            200,
                            bytes.length
                        );
                        exchange.getResponseBody().write(bytes);
                    }
                }
        );
        server.start();
        var credentials =
                new AccessTokenProvider() {
                    public String accessToken() {
                        return "test-token";
                    }

                    public void invalidate(String rejected) {}
                };
        try (var http = HttpClient.newBuilder().sslContext(ssl).build();
                var sdk =
                        new StorageClient(
                            origin,
                            null,
                            http,
                            credentials,
                            Duration.ofSeconds(3)
                        )) {
            assertEquals(
                0L,
                sdk.directory().probeBudgetBytes()
            );
            assertEquals(
                0L,
                sdk.directory().routingVersion()
            );
            var file = Files.writeString(
                directory.resolve("small"),
                "bytes"
            );
            assertEquals(
                "SUCCEEDED",
                sdk.put(
                    UUID.randomUUID(),
                    "key",
                    file,
                    "text/plain"
                ).status()
            );
        } finally {
            server.stop(0);
        }
        assertEquals(
            0,
            probes.get()
        );
    }
}
