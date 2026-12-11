package io.geostore.sdk.transfer;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.geostore.sdk.StorageClient;
import io.geostore.sdk.auth.AccessTokenProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.SSLContext;

@EnabledIfEnvironmentVariable(named = "GEO_EXPERIMENT_DIR", matches = ".+")
class SdkRoutingExperiment {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID BUCKET = UUID.fromString("8378dba8-a698-4c76-8b87-7ce13ffb46cf");
    private static final UUID REVISION = UUID.fromString("dfea4550-22c7-45f8-8f16-0ed947cfdff0");
    private static final int SAMPLES = 24;
    private final List<HttpsServer> servers = new ArrayList<>();
    private final List<Map<String, Object>> probes = new CopyOnWriteArrayList<>();
    private final List<String> choices = new CopyOnWriteArrayList<>();
    private final List<Map<String, Object>> samples = new ArrayList<>();
    private final Map<String, URI> endpoints = new LinkedHashMap<>();
    private final Map<String, Integer> latency = Map.of(
        "A",
        8,
        "B",
        25,
        "C",
        40
    );
    private final Map<String, Integer> goodputMiB = Map.of(
        "A",
        14,
        "B",
        2,
        "C",
        4
    );
    private byte[] source;
    private byte[] compressed;
    private SSLContext ssl;

    @Test
    void measureRealSdkOverShapedHttpsLoopback(@TempDir Path temp) throws Exception {
        ssl = LoopbackTls.create(temp);
        source = new byte[256 * 1024];
        var random = new Random(417);
        for (int i = 0; i < source.length; i++)
            source[i] = (byte) (i % 8 == 0 ? random.nextInt(256) : "geodata".charAt(i % 7));
        var buffer = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(buffer)) {
            gzip.write(source);
        }
        compressed = buffer.toByteArray();
        Path file = Files.write(
            temp.resolve("upload"),
            source
        );
        var output = Path.of(System.getenv("GEO_EXPERIMENT_DIR"));
        Files.createDirectories(output);
        try (var http =
                HttpClient.newBuilder()
                        .sslContext(ssl)
                        .version(HttpClient.Version.HTTP_1_1)
                        .build()) {
            for (String region : List.of(
                "A",
                "B",
                "C"
            ))
                endpoints.put(
                    region,
                    server(ex -> storage(
                        ex,
                        region
                    ))
                );
            URI adaptive = server(ex -> center(
                ex,
                true
            ));
            URI fixed = server(ex -> center(
                ex,
                false
            ));
            var credentials =
                    new AccessTokenProvider() {
                        public String accessToken() {
                            return "experiment";
                        }

                        public void invalidate(String token) {}
                    };
            for (String mode : List.of(
                "static",
                "adaptive"
            )) {
                int initial = choices.size();
                try (var sdk =
                        new StorageClient(
                            mode.equals("static") ? fixed : adaptive,
                            null,
                            http,
                            credentials,
                            Duration.ofSeconds(4)
                        )) {
                    sdk
                            .directory(); // Pay bootstrap outside the timed PUT; first PUT still
                                          // has no measurements.
                    for (int i = 0; i < SAMPLES; i++) {
                        long before = System.nanoTime();
                        var receipt =
                                sdk.put(
                                    BUCKET,
                                    "sample-" + i,
                                    file,
                                    "application/octet-stream"
                                );
                        double elapsed = milliseconds(before);
                        assertEquals(
                            "SUCCEEDED",
                            receipt.status()
                        );
                        String chosen = choices.get(initial + i);
                        samples.add(
                                Map.of(
                                    "series",
                                    "PUT " + mode,
                                    "trial",
                                    i + 1,
                                    "ms",
                                    elapsed,
                                    "region",
                                    chosen,
                                    "wireBytes",
                                    source.length
                                ));
                        Thread.sleep(150);
                    }
                    assertEquals(
                        "B",
                        choices.get(initial)
                    );
                }
            }
            for (int i = 0; i < SAMPLES; i++) {
                // Rotate series order so JVM warming or system contention cannot always favor the
                // same variant.
                for (int j = 0; j < 4; j++) {
                    int variant = (i + j) % 4;
                    boolean centrallyResolved = variant % 2 != 0;
                    String profile = variant < 2 ? "NONE" : "GZIP";
                    URI url = endpoints.get("B").resolve("/download/" + profile);
                    long before = System.nanoTime();
                    if (centrallyResolved) {
                        var redirect =
                                http.send(
                                    HttpRequest.newBuilder(fixed.resolve("/locate/" + profile))
                                                .GET()
                                                .build(),
                                    HttpResponse.BodyHandlers.discarding()
                                );
                        assertEquals(
                            307,
                            redirect.statusCode()
                        );
                        URI resolved =
                                URI.create(redirect.headers().firstValue("Location").orElseThrow());
                        assertEquals(
                            url,
                            resolved
                        );
                        url = resolved;
                    }
                    var response =
                            http.send(
                                HttpRequest.newBuilder(url).GET().build(),
                                HttpResponse.BodyHandlers.ofInputStream()
                            );
                    try (InputStream stream =
                            profile.equals("GZIP")
                                    ? new GZIPInputStream(response.body())
                                    : response.body()) {
                        assertArrayEquals(
                            source,
                            stream.readAllBytes()
                        );
                    }
                    samples.add(
                            Map.of(
                                "series",
                                "GET "
                                            + (centrallyResolved ? "center+region" : "region")
                                            + " "
                                            + profile,
                                "trial",
                                i + 1,
                                "ms",
                                milliseconds(before),
                                "region",
                                "B",
                                "wireBytes",
                                profile.equals("GZIP") ? compressed.length : source.length
                            ));
                }
            }
            var summary = new LinkedHashMap<String, Object>();
            summary.put(
                "java",
                System.getProperty("java.version")
            );
            summary.put(
                "os",
                System.getProperty("os.name") + " " + System.getProperty("os.arch")
            );
            summary.put(
                "samplesPerSeries",
                SAMPLES
            );
            summary.put(
                "sourceBytes",
                source.length
            );
            summary.put(
                "gzipBytes",
                compressed.length
            );
            summary.put(
                "latencyMs",
                latency
            );
            summary.put(
                "goodputMiBps",
                goodputMiB
            );
            summary.put(
                "centerLookupMs",
                20
            );
            summary.put(
                "probeBudgetBytes",
                393216
            );
            summary.put(
                "probes",
                List.copyOf(probes)
            );
            var grouped = new TreeMap<String, Object>();
            for (String series :
                    samples.stream().map(s -> (String) s.get("series")).distinct().toList()) {
                var rows = samples.stream().filter(s -> s.get("series").equals(series)).toList();
                var times =
                        rows.stream()
                                .map(s -> ((Number) s.get("ms")).doubleValue())
                                .sorted()
                                .toList();
                var counts = new TreeMap<String, Integer>();
                rows.forEach(s -> counts.merge(
                    (String) s.get("region"),
                    1,
                    Integer::sum
                ));
                grouped.put(
                    series,
                    Map.of(
                        "p50Ms",
                        times.get((int) Math.ceil(.5 * times.size()) - 1),
                        "p95Ms",
                        times.get((int) Math.ceil(.95 * times.size()) - 1),
                        "regions",
                        counts
                    )
                );
            }
            summary.put(
                "series",
                grouped
            );
            summary.put(
                "observations",
                samples
            );
            JSON.writerWithDefaultPrettyPrinter()
                    .writeValue(
                        output.resolve("sdk-routing.json").toFile(),
                        summary
                    );
        } finally {
            servers.forEach(s -> s.stop(0));
        }
    }

    private void center(
        HttpExchange ex,
        boolean adaptive
    ) throws IOException {
        if (ex.getRequestURI().getPath().startsWith("/locate/")) {
            delay(20);
            String profile = ex.getRequestURI().getPath().substring("/locate/".length());
            ex.getResponseHeaders()
                    .set(
                        "Location",
                        endpoints.get("B").resolve("/download/" + profile).toString()
                    );
            ex.sendResponseHeaders(
                307,
                -1
            );
        } else {
            json(
                ex,
                Map.of(
                    "regions",
                    endpoints.entrySet().stream()
                                    .map(e -> Map.of(
                                        "id",
                                        e.getKey(),
                                        "endpoint",
                                        e.getValue()
                                    ))
                                    .toList(),
                    "recommendedRegion",
                    "B",
                    "fallbackRegion",
                    "A",
                    "freshnessMs",
                    60000,
                    "minProbePauseMs",
                    5,
                    "probeBytes",
                    adaptive ? 131072 : 0,
                    "probeBudgetBytes",
                    adaptive ? 393216 : 0,
                    "budgetWindowMs",
                    60000,
                    "routingVersion",
                    1
                )
            );
        }
    }

    private void storage(
        HttpExchange ex,
        String region
    ) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.startsWith("/download/")) {
            byte[] bytes = path.endsWith("GZIP") ? compressed : source;
            delay(latency.get(region));
            ex.sendResponseHeaders(
                200,
                bytes.length
            );
            delay(wireDelay(
                region,
                bytes.length
            ));
            ex.getResponseBody().write(bytes);
            return;
        }
        int bytes = ex.getRequestBody().readAllBytes().length;
        delay(latency.get(region) + wireDelay(
            region,
            bytes
        ));
        if (path.endsWith("/probes")) {
            probes.add(Map.of(
                "region",
                region,
                "wireBytes",
                bytes
            ));
            ex.sendResponseHeaders(
                204,
                -1
            );
        } else {
            choices.add(region);
            json(
                ex,
                Map.of(
                    "status",
                    "SUCCEEDED",
                    "operationId",
                    ex.getRequestHeaders().getFirst("X-Operation-Id"),
                    "revisionId",
                    REVISION,
                    "representationId",
                    REVISION
                )
            );
        }
    }

    private long wireDelay(
        String region,
        int bytes
    ) {
        return Math.round(1000d * bytes / (1024 * 1024d * goodputMiB.get(region)));
    }

    private static double milliseconds(long before) {
        return Math.round((System.nanoTime() - before) / 1000d) / 1000d;
    }

    private static void delay(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static void json(
        HttpExchange ex,
        Object value
    ) throws IOException {
        byte[] b = JSON.writeValueAsBytes(value);
        ex.sendResponseHeaders(
            200,
            b.length
        );
        ex.getResponseBody().write(b);
    }

    private URI server(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        var s = HttpsServer.create(
            new InetSocketAddress(
                "localhost",
                0
            ),
            0
        );
        s.setHttpsConfigurator(new HttpsConfigurator(ssl));
        s.setExecutor(Executors.newThreadPerTaskExecutor(Thread.ofVirtual().factory()));
        s.createContext(
            "/",
            ex -> {
                    try (ex) {
                        handler.handle(ex);
                    }
                }
        );
        s.start();
        servers.add(s);
        return URI.create("https://localhost:" + s.getAddress().getPort());
    }
}
