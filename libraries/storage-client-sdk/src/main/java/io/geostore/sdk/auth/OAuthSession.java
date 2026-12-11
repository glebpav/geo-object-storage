package io.geostore.sdk.auth;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

public final class OAuthSession implements AccessTokenProvider {
    public static final class LoginRequiredException extends IOException {
        public LoginRequiredException() {
            super("Interactive login is required");
        }
    }

    private final HttpClient httpClient;
    private final URI issuer;
    private final String clientId;
    private final String secret;
    private final RefreshTokenStore refreshTokenStore;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private String cachedToken;
    private Instant expiresAt = Instant.EPOCH;

    private OAuthSession(
        HttpClient httpClient,
        URI issuer,
        String clientId,
        String secret,
        RefreshTokenStore refreshTokenStore
    ) {
        if (!"https".equalsIgnoreCase(issuer.getScheme())
                || issuer.getHost() == null
                || issuer.getUserInfo() != null
                || issuer.getQuery() != null
                || issuer.getFragment() != null
                || httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException(
                    "Identity requires a trusted HTTPS origin and redirects disabled");
        }
        this.httpClient = httpClient;
        this.issuer = issuer;
        this.clientId = Objects.requireNonNull(clientId);
        this.secret = secret;
        this.refreshTokenStore = refreshTokenStore;
    }

    public static OAuthSession service(
        HttpClient httpClient,
        URI issuer,
        String clientId,
        String clientSecret
    ) {
        return new OAuthSession(
            httpClient,
            issuer,
            clientId,
            Objects.requireNonNull(clientSecret),
            null
        );
    }

    public static OAuthSession user(
        HttpClient httpClient,
        URI issuer,
        String clientId,
        RefreshTokenStore refreshTokenStore
    ) {
        return new OAuthSession(
            httpClient,
            issuer,
            clientId,
            null,
            Objects.requireNonNull(refreshTokenStore)
        );
    }

    public synchronized PkceLogin beginLogin(URI redirectUri) {
        if (secret != null) {
            throw new IllegalStateException("A service account uses client credentials");
        }
        return new PkceLogin(
            issuer,
            clientId,
            redirectUri,
            this
        );
    }

    @Override
    public synchronized String accessToken() throws IOException, InterruptedException {
        if (cachedToken != null && Instant.now().plusSeconds(10).isBefore(expiresAt)) {
            return cachedToken;
        }
        if (secret != null) {
            return exchange(Map.of(
                "grant_type",
                "client_credentials",
                "audience",
                "geo-storage"
            ));
        }
        var refresh = refreshTokenStore.load().orElseThrow(LoginRequiredException::new);
        return exchange(Map.of(
            "grant_type",
            "refresh_token",
            "refresh_token",
            refresh
        ));
    }

    synchronized String exchange(Map<String, String> input)
            throws IOException, InterruptedException {
        var form = new LinkedHashMap<>(input);
        var request =
                HttpRequest.newBuilder(issuer.resolve("/oauth2/token"))
                        .timeout(Duration.ofSeconds(20))
                        .header(
                            "Content-Type",
                            "application/x-www-form-urlencoded"
                        );
        if (secret == null) {
            form.put(
                "client_id",
                clientId
            );
        } else {
            String basic = encode(clientId) + ":" + encode(secret);
            request.header(
                "Authorization",
                "Basic "
                            + Base64.getEncoder()
                                    .encodeToString(basic.getBytes(StandardCharsets.UTF_8))
            );
        }
        var response =
                httpClient.send(
                    request.POST(HttpRequest.BodyPublishers.ofString(form(form))).build(),
                    HttpResponse.BodyHandlers.ofString()
                );
        if (response.statusCode() != 200) {
            if (secret == null
                    && "refresh_token".equals(form.get("grant_type"))
                    && response.statusCode() == 400
                    && "invalid_grant"
                            .equals(
                                    objectMapper
                                            .readTree(response.body())
                                            .path("error")
                                            .asString())) {
                refreshTokenStore.clear();
                throw new LoginRequiredException();
            }
            throw new IOException(
                    "Identity token exchange failed with HTTP " + response.statusCode());
        }
        var json = objectMapper.readTree(response.body());
        String accessToken = json.path("access_token").asString("");
        long lifetime = json.path("expires_in").asLong(0);
        if (accessToken.isEmpty()
                || lifetime <= 0
                || !"Bearer".equalsIgnoreCase(json.path("token_type").asString())) {
            throw new IOException("Incomplete token response");
        }
        if (refreshTokenStore != null) {
            String refresh = json.path("refresh_token").asString("");
            if (refresh.isEmpty()) {
                throw new IOException("Missing rotated refresh credential");
            }
            refreshTokenStore.save(refresh);
        }
        expiresAt = Instant.now().plusSeconds(lifetime);
        cachedToken = accessToken;
        return cachedToken;
    }

    @Override
    public synchronized void invalidate(String rejectedToken) {
        if (Objects.equals(
            cachedToken,
            rejectedToken
        )) {
            cachedToken = null;
        }
    }

    static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(
            value,
            StandardCharsets.UTF_8
        );
    }
}
