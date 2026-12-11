package com.diploma.storage.probes;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;

/**
 * Test-only loopback proxy; the solver process is killed while its successful result reply is held.
 */
public class PolicyReplyGate {
    private static final Set<String> HOP =
            Set.of(
                "host",
                "connection",
                "upgrade",
                "http2-settings",
                "content-length",
                "transfer-encoding",
                "expect",
                "keep-alive",
                "proxy-connection"
            );
    private static final Path SIGNALS = Path.of("/probe/signals");
    private static final HttpClient CLIENT =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    public static void main(String[] args) throws IOException {
        for (var worker : Worker.values()) {
            var server = HttpServer.create(
                new InetSocketAddress(
                    "127.0.0.1",
                    worker.port
                ),
                32
            );
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext(
                "/",
                ex -> {
                        try (ex) {
                            forward(
                                ex,
                                args[0],
                                worker
                            );
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
            );
            server.start();
        }
    }

    private enum Worker {
        FIRST(18080),
        SECOND(18081);
        final int port;

        Worker(int port) {
            this.port = port;
        }
    }

    private static void forward(
        HttpExchange ex,
        String target,
        Worker worker
    )
            throws IOException, InterruptedException {
        var path = ex.getRequestURI().toString();
        var request =
                HttpRequest.newBuilder(URI.create(target + path)).timeout(Duration.ofSeconds(30));
        ex.getRequestHeaders()
                .forEach(
                        (name, values) -> {
                            if (!HOP.contains(name.toLowerCase(Locale.ROOT)))
                                values.forEach(value -> request.header(
                                    name,
                                    value
                                ));
                        });
        byte[] content = ex.getRequestBody().readAllBytes();
        var upstream =
                CLIENT.send(
                    request.method(
                        ex.getRequestMethod(),
                        content.length == 0
                                                ? HttpRequest.BodyPublishers.noBody()
                                                : HttpRequest.BodyPublishers.ofByteArray(content)
                    )
                                .build(),
                    HttpResponse.BodyHandlers.ofByteArray()
                );
        var marker = SIGNALS.resolve("job-id");
        if (Files.isRegularFile(marker)) {
            var prefix = "/internal/v1/evaluations/" + Files.readString(marker).strip();
            if (path.equals(prefix + "/input") || path.equals(prefix + "/result")) {
                Files.writeString(
                    SIGNALS.resolve("observations"),
                    worker
                                + " "
                                + ex.getRequestMethod()
                                + " "
                                + path
                                + " "
                                + upstream.statusCode()
                                + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
                );
                if (worker == Worker.FIRST
                        && path.endsWith("/result")
                        && upstream.statusCode() / 100 == 2) {
                    Files.writeString(
                        SIGNALS.resolve("result-committed"),
                        "accepted"
                    );
                    while (!Files.exists(SIGNALS.resolve("release"))) Thread.sleep(20);
                }
            }
        }
        upstream.headers()
                .map()
                .forEach(
                        (name, values) -> {
                            if (!HOP.contains(name.toLowerCase(Locale.ROOT)))
                                ex.getResponseHeaders().put(
                                    name,
                                    values
                                );
                        });
        byte[] body = upstream.body();
        ex.sendResponseHeaders(
            upstream.statusCode(),
            body.length == 0 ? -1 : body.length
        );
        if (body.length != 0) ex.getResponseBody().write(body);
    }
}
