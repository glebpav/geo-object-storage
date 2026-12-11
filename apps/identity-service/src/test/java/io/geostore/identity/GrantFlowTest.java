package io.geostore.identity;

import static org.assertj.core.api.Assertions.assertThat;

import io.geostore.identity.domain.TokenSecrets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.ObjectMapper;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class GrantFlowTest {
    @Container
    static final PostgreSQLContainer POSTGRESQL = new PostgreSQLContainer("postgres:17-alpine");

    @TempDir static Path secrets;
    private static final String CLIENT = "00000000-0000-4000-8000-000000000111";
    private static final String CONTROL = "00000000-0000-4000-8000-000000000101";
    private static final String CONTROL_SECRET = TokenSecrets.generate();
    private static final String SUBJECT = "00000000-0000-4000-8000-000000000211";
    private static final String SDK = "00000000-0000-4000-8000-000000000091";
    private static final String REDIRECT = "http://127.0.0.1:17173/callback";
    private static final String PASSWORD = TokenSecrets.generate();
    private static final String SECRET = TokenSecrets.generate();
    private static final ObjectMapper JSON = new ObjectMapper();

    @Value("${local.server.port}")
    int port;

    private final HttpClient client =
            HttpClient.newBuilder()
                    .cookieHandler(new CookieManager(
                        null,
                        CookiePolicy.ACCEPT_ALL
                    ))
                    .build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        registry.add(
            "spring.datasource.url",
            POSTGRESQL::getJdbcUrl
        );
        registry.add(
            "spring.datasource.username",
            POSTGRESQL::getUsername
        );
        registry.add(
            "spring.datasource.password",
            POSTGRESQL::getPassword
        );
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String key =
                Base64.getMimeEncoder()
                        .encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
        Path signing =
                Files.writeString(
                    secrets.resolve("signing.pem"),
                    "-----BEGIN PRIVATE KEY-----\n" + key + "\n-----END PRIVATE KEY-----\n"
                );
        Path password = Files.writeString(
            secrets.resolve("password"),
            PASSWORD
        );
        Path clients =
                Files.writeString(
                    secrets.resolve("clients.tsv"),
                    CLIENT
                                + "\t"
                                + SUBJECT
                                + "\tgeo-internal\t"
                                + SECRET
                                + "\n"
                                + CONTROL
                                + "\t00000000-0000-4000-8000-000000000201\tgeo-identity\t"
                                + CONTROL_SECRET
                );
        registry.add(
            "IDENTITY_SIGNING_KEY_FILE",
            signing::toString
        );
        registry.add(
            "IDENTITY_ADMIN_PASSWORD_FILE",
            password::toString
        );
        registry.add(
            "IDENTITY_CLIENTS_FILE",
            clients::toString
        );
    }

    @Test
    void serviceTokenIsBoundToItsClientAndAudience() throws Exception {
        var address = URI.create("http://localhost:" + port + "/oauth2/token");
        var request =
                HttpRequest.newBuilder(address)
                        .header(
                            "Authorization",
                            "Basic "
                                        + Base64.getEncoder()
                                                .encodeToString(
                                                        (CLIENT + ":" + SECRET)
                                                                .getBytes(StandardCharsets.UTF_8))
                        )
                        .header(
                            "Content-Type",
                            "application/x-www-form-urlencoded"
                        );
        var response =
                client.send(
                    request.POST(body("grant_type=client_credentials&audience=geo-internal"))
                                .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
        assertThat(response.statusCode()).isEqualTo(200);
        var result = JSON.readTree(response.body());
        assertThat(result.has("refresh_token")).isFalse();
        String[] token = result.get("access_token").asString().split("\\.");
        var payload = JSON.readTree(Base64.getUrlDecoder().decode(token[1]));
        assertThat(payload.get("sub").asString()).isEqualTo(SUBJECT);
        assertThat(payload.get("client_id").asString()).isEqualTo(CLIENT);
        var audience = payload.get("aud");
        assertThat(audience.isArray() ? audience.get(0).asString() : audience.asString())
                .isEqualTo("geo-internal");
        assertThat(JSON.readTree(Base64.getUrlDecoder().decode(token[0])).get("typ").asString())
                .isEqualTo("at+jwt");
        var rejected =
                client.send(
                    request.POST(body("grant_type=client_credentials&audience=geo-identity"))
                                .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
        assertThat(rejected.statusCode()).isEqualTo(400);
        var jwks = JSON.readTree(get("/oauth2/jwks").body()).get("keys").get(0);
        assertThat(jwks.has("d")).isFalse();
    }

    @Test
    void boundAuthorizationCodeAndRotatingRefreshWorkAcrossRequests() throws Exception {
        String verifier = TokenSecrets.generate();
        String query =
                encode(
                        Map.of(
                            "response_type",
                            "code",
                            "client_id",
                            SDK,
                            "redirect_uri",
                            REDIRECT,
                            "state",
                            "test-state",
                            "code_challenge_method",
                            "S256",
                            "code_challenge",
                            TokenSecrets.digest(verifier)
                        ));
        assertThat(get("/oauth2/authorize?" + query).statusCode()).isEqualTo(302);
        String loginPage = get("/login").body();
        var csrf = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(loginPage);
        assertThat(csrf.find()).isTrue();
        var login =
                post(
                    "/login",
                    Map.of(
                        "username",
                        "admin",
                        "password",
                        PASSWORD,
                        "_csrf",
                        csrf.group(1)
                    )
                );
        assertThat(login.statusCode()).isEqualTo(302);
        var invalidRedirect =
                get(
                        "/oauth2/authorize?"
                                + query.replace(
                                    URLEncoder.encode(
                                        REDIRECT,
                                        StandardCharsets.UTF_8
                                    ),
                                    URLEncoder.encode(
                                        "https://other.invalid/",
                                        StandardCharsets.UTF_8
                                    )
                                ));
        assertThat(invalidRedirect.statusCode()).isEqualTo(400);
        var issued = get("/oauth2/authorize?" + query);
        assertThat(issued.statusCode()).isEqualTo(302);
        String target = issued.headers().firstValue("Location").orElseThrow();
        assertThat(target).startsWith(REDIRECT + "?code=").contains("state=test-state");
        String code =
                URLDecoder.decode(
                    URI.create(target).getRawQuery().split("[=&]")[1],
                    StandardCharsets.UTF_8
                );
        assertThat(exchange(
            code,
            TokenSecrets.generate()
        ).statusCode()).isEqualTo(400);
        var exchanged = exchange(
            code,
            verifier
        );
        assertThat(exchanged.statusCode()).isEqualTo(200);
        assertThat(exchange(
            code,
            verifier
        ).statusCode()).isEqualTo(400);
        String first = JSON.readTree(exchanged.body()).get("refresh_token").asString();
        var refreshed = refresh(first);
        assertThat(refreshed.statusCode()).isEqualTo(200);
        String second = JSON.readTree(refreshed.body()).get("refresh_token").asString();
        assertThat(second).isNotEqualTo(first);
        assertThat(refresh(first).statusCode()).isEqualTo(400);
        assertThat(refresh(second).statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> exchange(
        String code,
        String verifier
    ) throws Exception {
        return post(
            "/oauth2/token",
            Map.of(
                "grant_type",
                "authorization_code",
                "client_id",
                SDK,
                "redirect_uri",
                REDIRECT,
                "code",
                code,
                "code_verifier",
                verifier
            )
        );
    }

    private HttpResponse<String> refresh(String credential) throws Exception {
        return post(
            "/oauth2/token",
            Map.of(
                "grant_type",
                "refresh_token",
                "client_id",
                SDK,
                "refresh_token",
                credential
            )
        );
    }

    @Test
    void onlyControlCanRegisterAndIssueRetriableCredentials() throws Exception {
        String control =
                JSON.readTree(serviceToken(
                    CONTROL,
                    CONTROL_SECRET,
                    "geo-identity"
                ).body())
                        .get("access_token")
                        .asString();
        String regional =
                JSON.readTree(serviceToken(
                    CLIENT,
                    SECRET,
                    "geo-internal"
                ).body())
                        .get("access_token")
                        .asString();
        var registration =
                Map.of(
                    "registrationId",
                    java.util.UUID.randomUUID(),
                    "kind",
                    "APPLICATION",
                    "audience",
                    "geo-storage",
                    "displayName",
                    "demo client"
                );
        assertThat(admin(
            regional,
            "POST",
            "/v1/clients",
            registration
        ).statusCode())
                .isEqualTo(401);
        var registered = admin(
            control,
            "POST",
            "/v1/clients",
            registration
        );
        assertThat(registered.statusCode()).isEqualTo(201);
        var first = JSON.readTree(registered.body());
        var clientId = first.get("clientId").asString();
        var firstSecret = first.get("secret").asString();
        var repeated = admin(
            control,
            "POST",
            "/v1/clients",
            registration
        );
        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(repeated.body()).get("clientId").asString()).isEqualTo(clientId);
        assertThat(repeated.body()).doesNotContain(firstSecret);
        assertThat(serviceToken(
            clientId,
            firstSecret,
            "geo-storage"
        ).statusCode()).isEqualTo(200);
        String path = "/v1/clients/" + clientId + "/credentials";
        var request = Map.of(
            "requestId",
            java.util.UUID.randomUUID()
        );
        var issued = admin(
            control,
            "POST",
            path,
            request
        );
        assertThat(issued.statusCode()).isEqualTo(201);
        String secret = JSON.readTree(issued.body()).get("secret").asString();
        var replay = admin(
            control,
            "POST",
            path,
            request
        );
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).doesNotContain(secret);
        assertThat(
                        admin(
                            control,
                            "DELETE",
                            path + "/" + first.get("credentialId").asString(),
                            null
                        )
                                .statusCode())
                .isEqualTo(204);
        assertThat(serviceToken(
            clientId,
            firstSecret,
            "geo-storage"
        ).statusCode()).isEqualTo(401);
        assertThat(serviceToken(
            clientId,
            secret,
            "geo-storage"
        ).statusCode()).isEqualTo(200);
        var list = admin(
            control,
            "GET",
            "/v1/clients",
            null
        );
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).doesNotContain(
            firstSecret,
            secret
        );
    }

    private HttpResponse<String> serviceToken(
        String id,
        String password,
        String audience
    )
            throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/oauth2/token"))
                        .header(
                            "Content-Type",
                            "application/x-www-form-urlencoded"
                        )
                        .header(
                            "Authorization",
                            "Basic "
                                        + Base64.getEncoder()
                                                .encodeToString(
                                                        (id + ":" + password)
                                                                .getBytes(StandardCharsets.UTF_8))
                        )
                        .POST(body("grant_type=client_credentials&audience=" + audience))
                        .build();
        return client.send(
            request,
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private HttpResponse<String> admin(
        String token,
        String method,
        String path,
        Object data
    )
            throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header(
                            "Content-Type",
                            "application/json"
                        )
                        .header(
                            "Authorization",
                            "Bearer " + token
                        )
                        .method(
                            method,
                            data == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : body(JSON.writeValueAsString(data))
                        )
                        .build();
        return client.send(
            request,
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private HttpResponse<String> post(
        String path,
        Map<String, String> data
    ) throws Exception {
        return client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header(
                            "Content-Type",
                            "application/x-www-form-urlencoded"
                        )
                        .POST(body(encode(data)))
                        .build(),
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private static HttpRequest.BodyPublisher body(String data) {
        return HttpRequest.BodyPublishers.ofString(data);
    }

    private static String encode(Map<String, String> data) {
        return data.entrySet().stream()
                .map(
                        e ->
                                URLEncoder.encode(
                                    e.getKey(),
                                    StandardCharsets.UTF_8
                                )
                                        + "="
                                        + URLEncoder.encode(
                                            e.getValue(),
                                            StandardCharsets.UTF_8
                                        ))
                .collect(Collectors.joining("&"));
    }
}
