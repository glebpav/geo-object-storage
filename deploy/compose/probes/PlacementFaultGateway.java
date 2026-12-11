package com.diploma.storage.probes;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Executors;

/** Test-only gateway. The S3 stream is stopped after its first block, or a committed result reply is dropped once. */
public class PlacementFaultGateway {
    private static final Path SIGNAL = Path.of("/signals");
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private static final Set<String> HOP = Set.of("connection","upgrade","http2-settings","content-length",
            "transfer-encoding","expect","keep-alive","proxy-connection");

    public static void main(String[] args) throws Exception {
        start(8333,"http://s3-b:8333",true);
        start(18080,"http://control:8080",false);
    }

    private static void start(int port,String upstream,boolean storage) throws IOException {
        var server=HttpServer.create(new InetSocketAddress("0.0.0.0",port),64);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/",exchange -> {
            try (exchange) {
                proxy(exchange,upstream,storage);
            } catch (Exception ignored) {
                // Dropped clients and forced connection loss are part of the fixture; never log credentials.
            }
        });
        server.start();
    }

    private static void proxy(HttpExchange exchange,String upstream,boolean storage) throws Exception {
        String path=exchange.getRequestURI().toString();
        var request=HttpRequest.newBuilder(URI.create(upstream+path)).timeout(Duration.ofMinutes(5));
        exchange.getRequestHeaders().forEach((name,values) -> {
            if (!HOP.contains(name.toLowerCase(Locale.ROOT))) values.forEach(value -> request.header(name,value));
        });
        byte[] body=exchange.getRequestBody().readAllBytes();
        request.method(exchange.getRequestMethod(),body.length==0 ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        var response=CLIENT.send(request.build(),HttpResponse.BodyHandlers.ofInputStream());
        try (var source=response.body()) {
            Path drop=SIGNAL.resolve("drop-result");
            if (!storage && path.endsWith("/result") && response.statusCode()/100==2
                    && Files.isRegularFile(drop) && path.contains(Files.readString(drop).strip())) {
                Files.deleteIfExists(drop);
                Files.writeString(SIGNAL.resolve("reply-lost"),"committed");
                exchange.sendResponseHeaders(502,-1);
                return;
            }
            response.headers().map().forEach((name,values) -> {
                if (!HOP.contains(name.toLowerCase(Locale.ROOT))) exchange.getResponseHeaders().put(name,values);
            });
            long size=response.headers().firstValueAsLong("content-length").orElse(0);
            if (exchange.getRequestMethod().equals("HEAD") || response.statusCode()==204) size=-1;
            exchange.sendResponseHeaders(response.statusCode(),size);
            if (size<0) return;
            var target=exchange.getResponseBody();
            Path stall=SIGNAL.resolve("stall-source");
            boolean selected=storage && exchange.getRequestMethod().equals("GET") && Files.isRegularFile(stall)
                    && path.contains(Files.readString(stall).strip());
            if (selected) {
                byte[] prefix=source.readNBytes(64*1024);
                target.write(prefix);
                target.flush();
                Files.writeString(SIGNAL.resolve("source-open"),Integer.toString(prefix.length));
                while (Files.exists(stall)) Thread.sleep(10);
                try {
                    source.transferTo(target);
                } finally {
                    source.close();
                    Files.writeString(SIGNAL.resolve("source-closed"),"closed");
                }
            } else {
                source.transferTo(target);
            }
        }
    }
}
