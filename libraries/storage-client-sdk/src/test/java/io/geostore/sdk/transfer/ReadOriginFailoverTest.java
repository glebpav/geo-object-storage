package io.geostore.sdk.transfer;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.geostore.sdk.StorageClient;
import io.geostore.sdk.auth.AccessTokenProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

class ReadOriginFailoverTest {
    record Contact(String region, String origin, UUID readId) {}

    @Test
    void routedReadBelongsToFirstRegionThatAdmittedIt(@TempDir Path temp) throws Exception {
        exercise(temp, false);
    }

    @Test
    void coldClientPrefersClosestReadyRegionAfterMiss(@TempDir Path temp) throws Exception {
        exercise(temp, true);
    }

    private static void exercise(
            Path temp,
            boolean coldMiss
    ) throws Exception {
        var ssl = LoopbackTls.create(temp);
        var endpoints = new ArrayList<HttpsServer>();
        var addresses = new ArrayList<Map<String, String>>();
        var contacts = new CopyOnWriteArrayList<Contact>();
        var json = new ObjectMapper();
        var content = new byte[] {42};
        var revision = UUID.randomUUID();
        try {
            for (var name : List.of(
                "A",
                "B",
                "C"
            )) {
                var server = HttpsServer.create(
                    new InetSocketAddress(
                        "localhost",
                        0
                    ),
                    0
                );
                endpoints.add(server);
                server.setHttpsConfigurator(new HttpsConfigurator(ssl));
                addresses.add(
                        Map.of(
                            "id",
                            name,
                            "endpoint",
                            "https://localhost:" + server.getAddress().getPort()
                        ));
                server.createContext(
                    "/",
                    ex -> {
                            try (ex) {
                                if (ex.getRequestURI().getPath().endsWith("/bootstrap")) {
                                    reply(
                                        ex,
                                        json.writeValueAsBytes(
                                                    Map.of(
                                                        "regions",
                                                        coldMiss ? addresses.reversed() : addresses,
                                                        "recommendedRegion",
                                                        coldMiss ? "C" : "A",
                                                        "fallbackRegion",
                                                        "B",
                                                        "freshnessMs",
                                                        60000,
                                                        "minProbePauseMs",
                                                        500,
                                                        "probeBytes",
                                                        0
                                                    ))
                                    );
                                    return;
                                }
                                contacts.add(
                                        new Contact(
                                            name,
                                            ex.getRequestHeaders().getFirst("X-Read-Origin"),
                                            UUID.fromString(
                                                        ex.getRequestHeaders()
                                                                .getFirst("X-Logical-Read-Id"))
                                        ));
                                if (!coldMiss && name.equals("A")) {
                                    ex.sendResponseHeaders(
                                        503,
                                        -1
                                    );
                                    return;
                                }
                                if (name.equals(coldMiss ? "C" : "B")) {
                                    ex.getResponseHeaders().set(
                                        "X-Storage-Response",
                                        "route"
                                    );
                                    reply(
                                        ex,
                                        json.writeValueAsBytes(
                                                    Map.of(
                                                        "replicas",
                                                        (coldMiss ? List.of("A", "B") : List.of("C"))
                                                                .stream().map(id -> Map.of(
                                                                        "regionId",
                                                                        id,
                                                                        "encodedLength",
                                                                        1
                                                                )).toList()
                                                    ))
                                    );
                                    return;
                                }
                                var headers = ex.getResponseHeaders();
                                headers.set(
                                    "X-Storage-Response",
                                    "data"
                                );
                                headers.set(
                                    "X-Profile",
                                    "NONE"
                                );
                                headers.set(
                                    "X-Encoded-Length",
                                    "1"
                                );
                                headers.set(
                                    "X-Source-Size",
                                    "1"
                                );
                                headers.set(
                                    "X-Revision-Id",
                                    revision.toString()
                                );
                                headers.set(
                                    "X-Checksum",
                                    HexFormat.of()
                                                .formatHex(
                                                        MultipartUploads.sha256().digest(content))
                                );
                                reply(
                                    ex,
                                    content
                                );
                            }
                        }
                );
                server.start();
            }
            var tokens =
                    new AccessTokenProvider() {
                        public String accessToken() {
                            return "test";
                        }

                        public void invalidate(String rejected) {}
                    };
            var origin = URI.create(addresses.getFirst().get("endpoint"));
            try (var http = HttpClient.newBuilder().sslContext(ssl).build();
                    var client =
                            new StorageClient(
                                origin,
                                null,
                                http,
                                tokens,
                                Duration.ofSeconds(5)
                            );
                    var download = client.get(
                        UUID.randomUUID(),
                        "object"
                    )) {
                assertArrayEquals(
                    content,
                    download.input().readAllBytes()
                );
            }
            assertEquals(
                coldMiss ? List.of("C","B") : List.of("A","B","C"),
                contacts.stream().map(Contact::region).toList()
            );
            assertEquals(
                coldMiss ? List.of("C","C") : List.of("A","B","B"),
                contacts.stream().map(Contact::origin).toList()
            );
            assertEquals(
                1,
                contacts.stream().map(Contact::readId).distinct().count()
            );
        } finally {
            endpoints.forEach(s -> s.stop(0));
        }
    }

    private static void reply(
        HttpExchange ex,
        byte[] value
    ) throws IOException {
        ex.sendResponseHeaders(
            200,
            value.length
        );
        ex.getResponseBody().write(value);
    }
}
