package io.geostore.sdk.transfer;

import io.geostore.sdk.auth.AccessTokenProvider;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

final class TransferHttp {
    private final HttpClient httpClient;
    private final AccessTokenProvider accessTokenProvider;

    TransferHttp(
        HttpClient httpClient,
        AccessTokenProvider accessTokenProvider
    ) {
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException(
                    "Authenticated file transfers require explicit regional routing");
        }
        this.httpClient = httpClient;
        this.accessTokenProvider = accessTokenProvider;
    }

    HttpResponse<InputStream> send(
        URI url,
        String method,
        HttpRequest.BodyPublisher body,
        Map<String, String> headers
    )
            throws IOException, InterruptedException {
        if (!"https".equalsIgnoreCase(url.getScheme())
                || url.getHost() == null
                || url.getUserInfo() != null
                || url.getFragment() != null) {
            throw new IllegalArgumentException("Expected a trusted regional HTTPS URL");
        }
        for (int attempt = 0; ; attempt++) {
            String token = accessTokenProvider.accessToken();
            var request =
                    HttpRequest.newBuilder(url)
                            .timeout(Duration.ofMinutes(2))
                            .header(
                                "Authorization",
                                "Bearer " + token
                            )
                            .method(
                                method,
                                body
                            );
            headers.forEach(request::header);
            var reply = httpClient.send(
                request.build(),
                HttpResponse.BodyHandlers.ofInputStream()
            );
            if (attempt == 0 && reply.statusCode() == 401) {
                reply.body().close();
                accessTokenProvider.invalidate(token);
            } else {
                return reply;
            }
        }
    }

    static final class StatusException extends IOException {
        private final int status;

        StatusException(int status) {
            super("Storage API returned HTTP " + status);
            this.status = status;
        }

        boolean requiresNewRoute() {
            return status == 409 || status == 412 || status == 416;
        }

        boolean transientFailure() {
            return status == 408 || status == 429 || status >= 500;
        }
    }
}
