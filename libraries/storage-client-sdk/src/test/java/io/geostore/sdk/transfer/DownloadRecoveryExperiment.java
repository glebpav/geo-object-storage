package io.geostore.sdk.transfer;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.geostore.sdk.auth.AccessTokenProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.ObjectMapper;

import java.io.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

@EnabledIfEnvironmentVariable(named = "GEO_EXPERIMENT_DIR", matches = ".+")
class DownloadRecoveryExperiment {
    private static final int MIB = 1024 * 1024;
    private static final int SOURCE_BYTES = 64 * MIB;
    private static final int RANGE_BYTES = MIB;
    private static final UUID REVISION = UUID.fromString("e291a3bc-2dbb-480d-859b-e33b4d31615c");

    @Test
    void recoversGzipWithBoundedHeapAndCountsActualTransfer(@TempDir Path temp) throws Exception {
        var classpath = new LinkedHashSet<String>();
        classpath.add(System.getProperty("java.class.path"));
        for (var loader = getClass().getClassLoader();
                loader != null;
                loader = loader.getParent()) {
            if (loader instanceof URLClassLoader urls)
                for (var url : urls.getURLs())
                    if (url.getProtocol().equals("file"))
                        classpath.add(Path.of(url.toURI()).toString());
        }
        Path log = temp.resolve("child.log");
        var process =
                new ProcessBuilder(
                    Path.of(
                        System.getProperty("java.home"),
                        "bin",
                        "java"
                    ).toString(),
                    "-Xmx40m",
                    "-cp",
                    String.join(
                        File.pathSeparator,
                        classpath
                    ),
                    getClass().getName(),
                    temp.toString(),
                    System.getenv("GEO_EXPERIMENT_DIR")
                )
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start();
        try {
            assertTrue(
                process.waitFor(
                    120,
                    TimeUnit.SECONDS
                ),
                "bounded-heap experiment timed out"
            );
            assertEquals(
                0,
                process.exitValue(),
                () -> {
                        try {
                            return Files.readString(log);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
            );
        } finally {
            process.destroyForcibly();
        }
    }

    enum Mode {
        MATCHING_GZIP,
        DIFFERENT_GZIP,
        FULL_200,
        REVOKED
    }

    record Result(
            long wireBytes,
            long repeatedBytes,
            long firstOffsetInC,
            long observedTempPeakBytes,
            long tempCeilingBytes,
            long observedHeapPeakBytes,
            boolean published,
            String oldOrNewSha256) {}

    public static void main(String[] args) throws Exception {
        Path temp = Path.of(args[0]), output = Path.of(args[1]);
        Path source = temp.resolve("source"),
                encoded = temp.resolve("source.gz"),
                other = temp.resolve("other.gz");
        var random = new Random(417);
        byte[] block = new byte[64 * 1024];
        try (var file = Files.newOutputStream(source);
                var compressed = new GZIPOutputStream(Files.newOutputStream(encoded))) {
            for (int position = 0; position < SOURCE_BYTES; position += block.length) {
                for (int i = 0; i < block.length; i++)
                    block[i] = (byte) (i % 8 == 0 ? random.nextInt(256) : i % 31);
                file.write(block);
                compressed.write(block);
            }
        }
        Files.copy(
            encoded,
            other
        );
        // Changing the gzip MTIME field preserves the decoded contents and encoded length.
        try (var header = new RandomAccessFile(
            other.toFile(),
            "rw"
        )) {
            header.seek(4);
            header.write(1);
        }
        var ssl = LoopbackTls.create(temp);
        var server = HttpsServer.create(
            new InetSocketAddress(
                "localhost",
                0
            ),
            0
        );
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.start();
        var origin = URI.create("https://localhost:" + server.getAddress().getPort());
        var token =
                new AccessTokenProvider() {
                    public String accessToken() {
                        return "test-token";
                    }

                    public void invalidate(String rejected) {}
                };
        var rows = new LinkedHashMap<Mode, Result>();
        String sourceSha = MultipartUploads.digestFile(source);
        try (var http = HttpClient.newBuilder().sslContext(ssl).build()) {
            var downloads = new ResumableDownloads(
                http,
                token
            );
            for (var mode : Mode.values()) {
                var root = Files.createDirectory(temp.resolve(mode.name()));
                var dest = Files.writeString(
                    root.resolve("output"),
                    "previous destination"
                );
                String oldSha = MultipartUploads.digestFile(dest);
                var b = new Region(
                    origin,
                    "/" + mode + "/B",
                    encoded,
                    sourceSha,
                    true,
                    mode
                );
                var c =
                        new Region(
                            origin,
                            "/" + mode + "/C",
                            mode == Mode.DIFFERENT_GZIP ? other : encoded,
                            sourceSha,
                            false,
                            mode
                        );
                server.createContext(
                    b.route.objectUrl().getPath(),
                    b::send
                );
                server.createContext(
                    c.route.objectUrl().getPath(),
                    c::send
                );
                var tempPeak = new AtomicLong();
                var heapPeak = new AtomicLong();
                try (var sampler = Executors.newSingleThreadScheduledExecutor()) {
                    var sampling =
                            sampler.scheduleWithFixedDelay(
                                () -> sample(
                                    root,
                                    tempPeak,
                                    heapPeak
                                ),
                                0,
                                1,
                                TimeUnit.MILLISECONDS
                            );
                    try {
                        if (mode == Mode.REVOKED) {
                            var failure =
                                    assertThrows(
                                        TransferHttp.StatusException.class,
                                        () ->
                                                    downloads.downloadTo(
                                                        dest,
                                                        "key",
                                                        failed ->
                                                                    failed == null
                                                                            ? b.route
                                                                            : c.route,
                                                        RANGE_BYTES
                                                    )
                                    );
                            assertTrue(failure.getMessage().endsWith("HTTP 403"));
                        } else {
                            downloads.downloadTo(
                                dest,
                                "key",
                                failed -> failed == null ? b.route : c.route,
                                RANGE_BYTES
                            );
                        }
                    } finally {
                        sampling.cancel(false);
                    }
                }
                String finalSha = MultipartUploads.digestFile(dest);
                assertEquals(
                    mode == Mode.REVOKED ? oldSha : sourceSha,
                    finalSha
                );
                long volume = b.delivered + c.delivered;
                long length = Files.size(encoded);
                assertEquals(
                    mode == Mode.REVOKED
                                ? RANGE_BYTES
                                : mode == Mode.MATCHING_GZIP ? length : length + RANGE_BYTES,
                    volume
                );
                assertEquals(
                    mode == Mode.DIFFERENT_GZIP ? 0 : RANGE_BYTES,
                    c.starts.getFirst()
                );
                long ceiling = mode == Mode.REVOKED ? RANGE_BYTES : SOURCE_BYTES + length;
                assertTrue(tempPeak.get() <= ceiling);
                if (mode != Mode.REVOKED) assertTrue(tempPeak.get() >= length);
                rows.put(
                    mode,
                    new Result(
                        volume,
                        mode == Mode.REVOKED ? 0 : volume - length,
                        c.starts.getFirst(),
                        tempPeak.get(),
                        ceiling,
                        heapPeak.get(),
                        mode != Mode.REVOKED,
                        finalSha
                    )
                );
            }
        } finally {
            server.stop(0);
        }
        Files.createDirectories(output);
        new ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValue(
                    output.resolve("download-recovery.json").toFile(),
                    Map.of(
                        "sourceBytes",
                        SOURCE_BYTES,
                        "encodedBytes",
                        Files.size(encoded),
                        "sourceSha256",
                        sourceSha,
                        "rangeBytes",
                        RANGE_BYTES,
                        "maxJavaHeapBytes",
                        Runtime.getRuntime().maxMemory(),
                        "results",
                        rows
                    )
                );
    }

    private static void sample(
        Path root,
        AtomicLong tempPeak,
        AtomicLong heapPeak
    ) {
        var memory = Runtime.getRuntime();
        heapPeak.accumulateAndGet(
            memory.totalMemory() - memory.freeMemory(),
            Math::max
        );
        try (var roots = Files.newDirectoryStream(
            root,
            ".geo-download-*"
        )) {
            for (var dir : roots) {
                long total = 0;
                for (var name : List.of(
                    "encoded",
                    "complete",
                    "decoded"
                )) {
                    try {
                        total += Files.size(dir.resolve(name));
                    } catch (NoSuchFileException ignored) {
                    }
                }
                tempPeak.accumulateAndGet(
                    total,
                    Math::max
                );
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static class Region {
        final ResumableDownloads.Candidate route;
        final List<Long> starts = new CopyOnWriteArrayList<>();
        final boolean first;
        final Mode mode;
        final Path encoded;
        volatile long delivered;

        Region(
            URI origin,
            String path,
            Path encoded,
            String sourceSha,
            boolean first,
            Mode mode
        )
                throws IOException {
            this.first = first;
            this.mode = mode;
            this.encoded = encoded;
            route =
                    new ResumableDownloads.Candidate(
                        origin.resolve(path),
                        REVISION,
                        SOURCE_BYTES,
                        sourceSha,
                        UUID.randomUUID(),
                        "GZIP",
                        Files.size(encoded),
                        MultipartUploads.digestFile(encoded)
                    );
        }

        void send(HttpExchange http) throws IOException {
            try (http) {
                var bounds = http.getRequestHeaders().getFirst("Range").substring(6).split("-");
                long offset = Long.parseLong(bounds[0]), end = Long.parseLong(bounds[1]);
                starts.add(offset);
                if (first && starts.size() > 1 || !first && mode == Mode.REVOKED) {
                    http.sendResponseHeaders(
                        first ? 503 : 403,
                        -1
                    );
                    return;
                }
                var h = http.getResponseHeaders();
                h.set(
                    "X-Storage-Response",
                    "data"
                );
                h.set(
                    "X-Revision-Id",
                    REVISION.toString()
                );
                h.set(
                    "X-Representation-Id",
                    route.representationId().toString()
                );
                h.set(
                    "X-Profile",
                    "GZIP"
                );
                h.set(
                    "X-Source-Size",
                    Long.toString(route.sourceBytes())
                );
                h.set(
                    "X-Encoded-Length",
                    Long.toString(route.encodedBytes())
                );
                h.set(
                    "X-Checksum",
                    route.sourceChecksum()
                );
                h.set(
                    "X-Encoded-Checksum",
                    route.encodedChecksum()
                );
                boolean full = !first && mode == Mode.FULL_200;
                if (full) {
                    offset = 0;
                    end = route.encodedBytes() - 1;
                } else
                    h.set(
                        "Content-Range",
                        "bytes " + offset + "-" + end + "/" + route.encodedBytes()
                    );
                long count = end - offset + 1;
                http.sendResponseHeaders(
                    full ? 200 : 206,
                    count
                );
                try (var f = new RandomAccessFile(
                    encoded.toFile(),
                    "r"
                )) {
                    f.seek(offset);
                    byte[] buffer = new byte[32 * 1024];
                    while (count > 0) {
                        int size = (int) Math.min(
                            count,
                            buffer.length
                        );
                        f.readFully(
                            buffer,
                            0,
                            size
                        );
                        http.getResponseBody().write(
                            buffer,
                            0,
                            size
                        );
                        count -= size;
                        delivered += size;
                    }
                }
            }
        }
    }
}
