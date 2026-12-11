package io.geostore.sdk.transfer;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.geostore.sdk.auth.AccessTokenProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.SSLContext;

class TransferTest {
    private static SSLContext sslContext;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID REVISION = UUID.randomUUID();
    private static final byte[] SOURCE =
            "deterministic storage test data".getBytes(StandardCharsets.UTF_8);
    private static final AccessTokenProvider TOKEN =
            new AccessTokenProvider() {
                public String accessToken() {
                    return "test-token";
                }

                public void invalidate(String rejected) {}
            };

    @TempDir Path directory;
    private final List<HttpsServer> servers = new ArrayList<>();
    private final List<Throwable> handlerFailures = new CopyOnWriteArrayList<>();
    private final HttpClient httpClient = HttpClient.newBuilder().sslContext(sslContext).build();

    @BeforeAll
    static void certificate(@TempDir Path path) throws Exception {
        sslContext = LoopbackTls.create(path);
    }

    @AfterEach
    void stop() {
        httpClient.close();
        servers.forEach(server -> server.stop(0));
        if (!handlerFailures.isEmpty()) {
            throw new AssertionError(
                "Unexpected regional request",
                handlerFailures.getFirst()
            );
        }
    }

    @Test
    void compatibleRegionResumesAtFirstUnconfirmedByte() throws Exception {
        var b = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        b.failAfter = 1;
        var c = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        var first = b.start();
        var second = c.start();
        Path target = directory.resolve("result");
        downloads().downloadTo(
            target,
            "bucket:key",
            failed -> failed == null ? first : second,
            7
        );
        assertArrayEquals(
            SOURCE,
            Files.readAllBytes(target)
        );
        assertEquals(
            List.of(
                0,
                7
            ),
            b.starts
        );
        assertEquals(
            7,
            c.starts.getFirst()
        );
        assertNotEquals(
            first.representationId(),
            second.representationId()
        );
    }

    @Test
    void incompatibleRepresentationRestartsAtZeroAndGzipIsDecoded() throws Exception {
        var b = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        b.failAfter = 1;
        var c = new DownloadEndpoint(
            "GZIP",
            gzip(SOURCE)
        );
        var first = b.start();
        var second = c.start();
        Path target = directory.resolve("result");
        downloads().downloadTo(
            target,
            "bucket:key",
            failed -> failed == null ? first : second,
            9
        );
        assertEquals(
            0,
            c.starts.getFirst()
        );
        assertArrayEquals(
            SOURCE,
            Files.readAllBytes(target)
        );
    }

    @Test
    void interruptedInvocationResumesFromDiskAndHandlesFullResponse() throws Exception {
        var b = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        b.failAfter = 1;
        var first = b.start();
        Path target = directory.resolve("result");
        Files.writeString(
            target,
            "old destination"
        );
        assertThrows(
            IOException.class,
            () -> downloads().downloadTo(
                target,
                "key",
                failed -> first,
                4
            )
        );
        assertEquals(
            "old destination",
            Files.readString(target)
        );
        var c = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        c.returnFull = true;
        var second = c.start();
        downloads().downloadTo(
            target,
            "key",
            failed -> second,
            4
        );
        assertEquals(
            List.of(4),
            c.starts
        );
        assertArrayEquals(
            SOURCE,
            Files.readAllBytes(target)
        );
    }

    @Test
    void changedRevisionAndRevokedReadNeverPublishLocalPartial() throws Exception {
        var b = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        b.failAfter = 1;
        var first = b.start();
        var other = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        other.revision = UUID.randomUUID();
        var second = other.start();
        Path target = directory.resolve("result");
        Files.writeString(
            target,
            "original"
        );
        IOException changed =
                assertThrows(
                    IOException.class,
                    () ->
                                downloads()
                                        .downloadTo(
                                            target,
                                            "key",
                                            failed -> failed == null ? first : second,
                                            4
                                        )
                );
        assertTrue(changed.getMessage().contains("revision changed"));
        assertTrue(other.starts.isEmpty());
        var revoked = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        revoked.failAfter = 0;
        revoked.failure = 403;
        var denied = revoked.start();
        var resolves = new AtomicInteger();
        assertThrows(
            IOException.class,
            () ->
                        downloads()
                                .downloadTo(
                                    target,
                                    "key",
                                    failed -> {
                                            resolves.incrementAndGet();
                                            return denied;
                                        },
                                    4
                                )
        );
        assertEquals(
            1,
            resolves.get()
        );
        assertEquals(
            "original",
            Files.readString(target)
        );
    }

    @Test
    void corruptFinalRepresentationAndInvalidRangeLeaveDestinationIntact() throws Exception {
        var corrupt = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        corrupt.corruptPayload = true;
        var bad = corrupt.start();
        Path target = directory.resolve("file");
        Files.writeString(
            target,
            "keep"
        );
        assertThrows(
            IOException.class,
            () -> downloads().downloadTo(
                target,
                "key",
                failed -> bad,
                7
            )
        );
        assertEquals(
            "keep",
            Files.readString(target)
        );
        var mismatch = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        mismatch.invalidRange = true;
        var wrongRange = mismatch.start();
        assertThrows(
            IOException.class,
            () -> downloads().downloadTo(
                target,
                "key",
                failed -> wrongRange,
                7
            )
        );
        assertEquals(
            "keep",
            Files.readString(target)
        );
    }

    @Test
    void multipartResumesInSameSessionAfterLosingPartReceipt() throws Exception {
        int partBytes = 5 * 1024 * 1024;
        byte[] contents = new byte[3 * partBytes + 1];
        new java.util.Random(12).nextBytes(contents);
        var session = UUID.randomUUID();
        var request = uploadRequest();
        var parts = new CopyOnWriteArrayList<Integer>();
        var stored = new java.util.concurrent.ConcurrentHashMap<Integer, String>();
        var opens = new AtomicInteger();
        URI endpoint =
                endpoint(
                        exchange -> {
                            String path = exchange.getRequestURI().getPath();
                            if (path.endsWith("/uploads")) {
                                opens.incrementAndGet();
                                assertEquals(
                                    request.operationId().toString(),
                                    exchange.getRequestHeaders().getFirst("X-Operation-Id")
                                );
                                var meta = JSON.readTree(exchange.getRequestBody().readAllBytes());
                                assertEquals(
                                    sha(contents),
                                    meta.get("sourceChecksum").asString()
                                );
                                json(
                                    exchange,
                                    Map.of(
                                        "sessionId",
                                        session
                                    )
                                );
                            } else if (path.endsWith("/" + session)) {
                                json(
                                    exchange,
                                    Map.of(
                                        "parts",
                                        stored.entrySet().stream()
                                                        .map(
                                                                e ->
                                                                        Map.of(
                                                                            "number",
                                                                            e.getKey(),
                                                                            "checksum",
                                                                            e.getValue()
                                                                        ))
                                                        .toList()
                                    )
                                );
                            } else if (path.contains("/parts/")) {
                                int number =
                                        Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
                                byte[] bytes = exchange.getRequestBody().readAllBytes();
                                assertEquals(
                                    sha(bytes),
                                    exchange.getRequestHeaders().getFirst("X-Part-SHA256")
                                );
                                assertArrayEquals(
                                    Arrays.copyOfRange(
                                        contents,
                                        (number - 1) * partBytes,
                                        Math.min(
                                            number * partBytes,
                                            contents.length
                                        )
                                    ),
                                    bytes
                                );
                                stored.put(
                                    number,
                                    sha(bytes)
                                );
                                parts.add(number);
                                exchange.sendResponseHeaders(
                                    number == 1 ? 503 : 204,
                                    -1
                                );
                            } else {
                                assertTrue(path.endsWith("/complete"));
                                json(
                                    exchange,
                                    Map.of(
                                        "status",
                                        "SUCCEEDED"
                                    )
                                );
                            }
                        });
        Path source = Files.write(
            directory.resolve("input"),
            contents
        );
        var lookups = new AtomicInteger();
        var result =
                new MultipartUploads(
                    httpClient,
                    TOKEN
                )
                        .put(
                            source,
                            request,
                            List.of(endpoint),
                            partBytes,
                            op -> {
                                    lookups.incrementAndGet();
                                    return Optional.empty();
                                }
                        );
        assertEquals(
            "SUCCEEDED",
            result.get("status").asString()
        );
        assertEquals(
            1,
            lookups.get()
        );
        assertEquals(
            1,
            opens.get()
        );
        assertEquals(
            List.of(
                1,
                2,
                3,
                4
            ),
            parts
        );
    }

    @Test
    void uncertainCompletionConsultsCenterBeforeStartingNewPhysicalAttempt() throws Exception {
        var request = uploadRequest();
        var attempts = new CopyOnWriteArrayList<String>();
        var operations = new CopyOnWriteArrayList<String>();
        var session = UUID.randomUUID();
        URI b =
                endpoint(
                        exchange -> {
                            if (exchange.getRequestURI().getPath().endsWith("/uploads")) {
                                attempts.add(
                                        JSON.readTree(exchange.getRequestBody().readAllBytes())
                                                .get("attemptId")
                                                .asString());
                                operations.add(
                                        exchange.getRequestHeaders().getFirst("X-Operation-Id"));
                            }
                            exchange.sendResponseHeaders(
                                503,
                                -1
                            );
                        });
        URI c =
                endpoint(
                        exchange -> {
                            String path = exchange.getRequestURI().getPath();
                            if (path.endsWith("/uploads")) {
                                attempts.add(
                                        JSON.readTree(exchange.getRequestBody().readAllBytes())
                                                .get("attemptId")
                                                .asString());
                                operations.add(
                                        exchange.getRequestHeaders().getFirst("X-Operation-Id"));
                                json(
                                    exchange,
                                    Map.of(
                                        "sessionId",
                                        session
                                    )
                                );
                            } else if (path.endsWith("/" + session)) {
                                json(
                                    exchange,
                                    Map.of(
                                        "parts",
                                        List.of()
                                    )
                                );
                            } else if (path.endsWith("/complete")) {
                                exchange.sendResponseHeaders(
                                    503,
                                    -1
                                );
                            } else {
                                exchange.getRequestBody().readAllBytes();
                                exchange.sendResponseHeaders(
                                    204,
                                    -1
                                );
                            }
                        });
        Path source = Files.write(
            directory.resolve("input"),
            SOURCE
        );
        var lookups = new AtomicInteger();
        var result =
                new MultipartUploads(
                    httpClient,
                    TOKEN
                )
                        .put(
                            source,
                            request,
                            List.of(
                                b,
                                c
                            ),
                            64,
                            op ->
                                        lookups.incrementAndGet() < 3
                                                ? Optional.empty()
                                                : Optional.of(
                                                        JSON.readTree(
                                                                "{\"status\":\"SUCCEEDED\"}"))
                        );
        assertEquals(
            "SUCCEEDED",
            result.get("status").asString()
        );
        assertEquals(
            2,
            attempts.stream().distinct().count()
        );
        assertEquals(
            3,
            lookups.get()
        );
        assertEquals(
            List.of(request.operationId().toString()),
            operations.stream().distinct().toList()
        );
    }

    @Test
    void facadeResolvesRegionalCatalogWithoutTrustingReturnedHosts() throws Exception {
        var bucket = UUID.randomUUID();
        var download = new DownloadEndpoint(
            "NONE",
            SOURCE
        );
        var candidate = download.start();
        URI dataEndpoint = URI.create("https://" + candidate.objectUrl().getAuthority());
        var origins = new CopyOnWriteArrayList<String>();
        var readIds = new CopyOnWriteArrayList<String>();
        URI entry =
                endpoint(
                        exchange -> {
                            assertTrue(
                                    exchange.getRequestURI().getQuery().contains("routeOnly=true"));
                            origins.add(exchange.getRequestHeaders().getFirst("X-Read-Origin"));
                            readIds.add(exchange.getRequestHeaders().getFirst("X-Logical-Read-Id"));
                            var replica =
                                    Map.of(
                                        "regionId",
                                        "B",
                                        "endpoint",
                                        dataEndpoint.toString(),
                                        "representationId",
                                        candidate.representationId(),
                                        "profile",
                                        "NONE",
                                        "encodedLength",
                                        SOURCE.length,
                                        "encodedChecksum",
                                        sha(SOURCE)
                                    );
                            var untrusted = new java.util.HashMap<>(replica);
                            untrusted.put(
                                "regionId",
                                "X"
                            );
                            untrusted.put(
                                "endpoint",
                                "https://untrusted.invalid"
                            );
                            exchange.getResponseHeaders().set(
                                "X-Storage-Response",
                                "route"
                            );
                            json(
                                exchange,
                                Map.of(
                                    "bucketId",
                                    bucket,
                                    "key",
                                    "nested/key",
                                    "revisionId",
                                    REVISION,
                                    "catalogRevision",
                                    10,
                                    "sourceSize",
                                    SOURCE.length,
                                    "checksum",
                                    sha(SOURCE),
                                    "contentType",
                                    "text/plain",
                                    "replicas",
                                    List.of(
                                        untrusted,
                                        replica
                                    )
                                )
                            );
                        });
        Path target = directory.resolve("download");
        try (var selector = new io.geostore.sdk.routing.RegionSelector()) {
            new RegionalDownloads(
                httpClient,
                TOKEN,
                selector
            )
                    .downloadTo(
                        target,
                        bucket,
                        "nested/key",
                        Map.of(
                            "A",
                            entry,
                            "B",
                            dataEndpoint
                        ),
                        List.of(
                            "A",
                            "B"
                        ),
                        5
                    );
        }
        assertEquals(
            List.of("A"),
            origins
        );
        assertEquals(
            1,
            readIds.size()
        );
        assertEquals(
            readIds,
            download.readIds.stream().distinct().toList()
        );
        assertArrayEquals(
            SOURCE,
            Files.readAllBytes(target)
        );
    }

    @Test
    void opaqueMultipartOutcomeExposesOriginalOperationId() throws Exception {
        var failed = endpoint(exchange -> exchange.sendResponseHeaders(
            503,
            -1
        ));
        var center =
                endpoint(
                        exchange -> {
                            if (exchange.getRequestURI().getPath().endsWith("bootstrap")) {
                                json(
                                    exchange,
                                    Map.of(
                                        "regions",
                                        List.of(Map.of(
                                            "id",
                                            "A",
                                            "endpoint",
                                            failed
                                        )),
                                        "recommendedRegion",
                                        "A",
                                        "fallbackRegion",
                                        "A",
                                        "freshnessMs",
                                        6000,
                                        "minProbePauseMs",
                                        1000,
                                        "probeBytes",
                                        0,
                                        "probeBudgetBytes",
                                        0,
                                        "budgetWindowMs",
                                        6000,
                                        "routingVersion",
                                        1
                                    )
                                );
                            } else exchange.sendResponseHeaders(
                                503,
                                -1
                            );
                        });
        var op = UUID.randomUUID();
        Path file = directory.resolve("large");
        try (var bytes = new java.io.RandomAccessFile(
            file.toFile(),
            "rw"
        )) {
            bytes.setLength(16L * 1024 * 1024);
        }
        try (var sdk =
                new io.geostore.sdk.StorageClient(
                    center,
                    null,
                    httpClient,
                    TOKEN,
                    java.time.Duration.ofSeconds(2)
                )) {
            var error =
                    assertThrows(
                        io.geostore.sdk.StorageClient.UnknownWrite.class,
                        () ->
                                    sdk.put(
                                        UUID.randomUUID(),
                                        "object",
                                        file,
                                        "application/octet-stream",
                                        op,
                                        null
                                    )
                    );
            assertEquals(
                op,
                error.operationId()
            );
        }
    }

    private MultipartUploads.Request uploadRequest() {
        return new MultipartUploads.Request(
            UUID.randomUUID(),
            "path/key",
            UUID.randomUUID(),
            null,
            "text/plain"
        );
    }

    private ResumableDownloads downloads() {
        return new ResumableDownloads(
            httpClient,
            TOKEN
        );
    }

    private class DownloadEndpoint {
        private final String profile;
        private final byte[] representation;
        private final UUID representationId = UUID.randomUUID();
        private UUID revision = REVISION;
        private final List<Integer> starts = new CopyOnWriteArrayList<>();
        private final List<String> readIds = new CopyOnWriteArrayList<>();
        private int failAfter = Integer.MAX_VALUE;
        private int failure = 503;
        private boolean returnFull;
        private boolean invalidRange;
        private boolean corruptPayload;

        DownloadEndpoint(
            String profile,
            byte[] representation
        ) {
            this.profile = profile;
            this.representation = representation;
        }

        ResumableDownloads.Candidate start() throws IOException {
            URI region =
                    endpoint(
                            exchange -> {
                                var request = exchange.getRequestHeaders();
                                if (request.getFirst("X-Logical-Read-Id") != null) {
                                    readIds.add(request.getFirst("X-Logical-Read-Id"));
                                }
                                assertEquals(
                                    revision.toString(),
                                    request.getFirst("X-Expected-Revision")
                                );
                                assertEquals(
                                    representationId.toString(),
                                    request.getFirst("X-Expected-Representation")
                                );
                                assertEquals(
                                    sha(representation),
                                    request.getFirst("X-Expected-Encoded-Checksum")
                                );
                                assertEquals(
                                    "identity",
                                    request.getFirst("Accept-Encoding")
                                );
                                String[] bounds = request.getFirst("Range").substring(6).split("-");
                                int start = Integer.parseInt(bounds[0]);
                                int end = Integer.parseInt(bounds[1]);
                                starts.add(start);
                                if (starts.size() > failAfter) {
                                    exchange.sendResponseHeaders(
                                        failure,
                                        -1
                                    );
                                    return;
                                }
                                var headers = exchange.getResponseHeaders();
                                headers.set(
                                    "X-Storage-Response",
                                    "data"
                                );
                                headers.set(
                                    "X-Revision-Id",
                                    revision.toString()
                                );
                                headers.set(
                                    "X-Representation-Id",
                                    representationId.toString()
                                );
                                headers.set(
                                    "X-Profile",
                                    profile
                                );
                                headers.set(
                                    "X-Source-Size",
                                    String.valueOf(SOURCE.length)
                                );
                                headers.set(
                                    "X-Checksum",
                                    sha(SOURCE)
                                );
                                headers.set(
                                    "X-Encoded-Checksum",
                                    sha(representation)
                                );
                                headers.set(
                                    "X-Encoded-Length",
                                    String.valueOf(representation.length)
                                );
                                headers.set(
                                    "Content-Range",
                                    "bytes "
                                                + (invalidRange ? start + 1 : start)
                                                + "-"
                                                + end
                                                + "/"
                                                + representation.length
                                );
                                byte[] bytes =
                                        returnFull
                                                ? representation.clone()
                                                : Arrays.copyOfRange(
                                                    representation,
                                                    start,
                                                    end + 1
                                                );
                                if (corruptPayload) bytes[0] ^= 1;
                                exchange.sendResponseHeaders(
                                    returnFull ? 200 : 206,
                                    bytes.length
                                );
                                exchange.getResponseBody().write(bytes);
                            });
            return new ResumableDownloads.Candidate(
                region.resolve("/objects?key=test"),
                revision,
                SOURCE.length,
                sha(SOURCE),
                representationId,
                profile,
                representation.length,
                sha(representation)
            );
        }
    }

    private URI endpoint(HttpHandler handler) throws IOException {
        var server = HttpsServer.create(
            new InetSocketAddress(
                "localhost",
                0
            ),
            0
        );
        server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
        server.createContext(
            "/",
            exchange -> {
                    try (exchange) {
                        assertEquals(
                            "Bearer test-token",
                            exchange.getRequestHeaders().getFirst("Authorization")
                        );
                        handler.handle(exchange);
                    } catch (Throwable t) {
                        handlerFailures.add(t);
                    }
                }
        );
        server.start();
        servers.add(server);
        return URI.create("https://localhost:" + server.getAddress().getPort());
    }

    private static void json(
        HttpExchange exchange,
        Object value
    ) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(value);
        exchange.sendResponseHeaders(
            200,
            bytes.length
        );
        exchange.getResponseBody().write(bytes);
    }

    private static String sha(byte[] value) {
        return HexFormat.of().formatHex(MultipartUploads.sha256().digest(value));
    }

    private static byte[] gzip(byte[] input) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes)) {
            gzip.write(input);
        }
        return bytes.toByteArray();
    }
}
