package io.geostore.sdk.auth;

import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Opens the system browser and accepts a single callback on the registered loopback address. */
public final class BrowserLogin {
    @FunctionalInterface
    public interface Browser {
        void open(URI authorizationUri) throws IOException;
    }

    private BrowserLogin() {}

    public static void login(
        OAuthSession oauthSession,
        URI redirectUri,
        Duration timeout
    )
            throws IOException, InterruptedException {
        login(
            oauthSession,
            redirectUri,
            timeout,
            uri -> Desktop.getDesktop().browse(uri)
        );
    }

    public static void login(
        OAuthSession oauthSession,
        URI redirectUri,
        Duration timeout,
        Browser browser
    )
            throws IOException, InterruptedException {
        if (!"http".equals(redirectUri.getScheme())
                || !"127.0.0.1".equals(redirectUri.getHost())
                || redirectUri.getPort() < 1
                || redirectUri.getPath().isEmpty()
                || timeout.isNegative()
                || timeout.isZero()) {
            throw new IllegalArgumentException(
                    "Use a registered IPv4 loopback callback with a port and path");
        }
        var login = oauthSession.beginLogin(redirectUri);
        var callback = new CompletableFuture<URI>();
        var address =
                new InetSocketAddress(
                    InetAddress.getByName("127.0.0.1"),
                    redirectUri.getPort()
                );
        var server = HttpServer.create(
            address,
            4
        );
        server.createContext(
            redirectUri.getPath(),
            exchange -> {
                    try (exchange) {
                        var uri = exchange.getRequestURI();
                        if (!"GET".equals(exchange.getRequestMethod())
                                || !redirectUri.getRawPath().equals(uri.getRawPath())
                                || uri.getRawQuery() == null) {
                            exchange.sendResponseHeaders(
                                400,
                                -1
                            );
                            return;
                        }
                        var received = URI.create(redirectUri + "?" + uri.getRawQuery());
                        if (!login.matchesState(received)) {
                            exchange.sendResponseHeaders(
                                400,
                                -1
                            );
                            return;
                        }
                        byte[] message =
                                "You can return to the storage application."
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set(
                            "Cache-Control",
                            "no-store"
                        );
                        exchange.getResponseHeaders()
                                .set(
                                    "Content-Type",
                                    "text/plain; charset=UTF-8"
                                );
                        exchange.sendResponseHeaders(
                            200,
                            message.length
                        );
                        exchange.getResponseBody().write(message);
                        callback.complete(received);
                    }
                }
        );
        server.start();
        try {
            browser.open(login.authorizationUri());
            login.complete(callback.get(
                timeout.toMillis(),
                TimeUnit.MILLISECONDS
            ));
        } catch (ExecutionException | TimeoutException unavailable) {
            throw new IOException(
                "Browser login did not finish",
                unavailable
            );
        } finally {
            server.stop(0);
        }
    }
}
