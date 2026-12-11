package io.geostore.region.adapter.control;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

@Component
public class ControlClient {
    public record Token(String access_token, long expires_in) {
        @Override
        public String toString() {
            return "Service access token";
        }
    }

    private final RestClient controlApi;
    private final RestClient identityApi;
    private final String clientId;
    private final Path secretFile;
    private Token token;
    private Instant refreshAt = Instant.EPOCH;

    public ControlClient(
        @Value("${CONTROL_URL}") String controlUrl,
        @Value("${IDENTITY_URL}") String identityUrl,
        @Value("${SERVICE_CLIENT_ID}") String clientId,
        @Value("${SERVICE_CLIENT_SECRET_FILE}") Path secretFile
    ) {
        var requests =
                new org.springframework.http.client.JdkClientHttpRequestFactory(
                        java.net.http.HttpClient.newBuilder()
                                .connectTimeout(java.time.Duration.ofSeconds(3))
                                .build());
        requests.setReadTimeout(java.time.Duration.ofSeconds(8));
        this.identityApi =
                RestClient.builder().baseUrl(identityUrl).requestFactory(requests).build();
        this.clientId = clientId;
        this.secretFile = secretFile;
        this.controlApi =
                RestClient.builder()
                        .requestFactory(requests)
                        .baseUrl(controlUrl)
                        .requestInterceptor(
                                (request, body, execution) -> {
                                    request.getHeaders().setBearerAuth(accessToken());
                                    return execution.execute(
                                        request,
                                        body
                                    );
                                })
                        .build();
    }

    public RestClient api() {
        return controlApi;
    }

    private synchronized String accessToken() throws java.io.IOException {
        Instant now = Instant.now();
        if (token == null || !now.isBefore(refreshAt)) {
            var form = new LinkedMultiValueMap<String, String>();
            form.add(
                "grant_type",
                "client_credentials"
            );
            form.add(
                "audience",
                "geo-internal"
            );
            String secret = Files.readString(secretFile).strip();
            token =
                    identityApi
                            .post()
                            .uri("/oauth2/token")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .headers(headers -> headers.setBasicAuth(
                                clientId,
                                secret
                            ))
                            .body(form)
                            .retrieve()
                            .body(Token.class);
            if (token == null || token.access_token() == null) {
                throw new java.io.IOException("Identity returned no service token");
            }
            refreshAt = now.plusSeconds(Math.max(
                0,
                token.expires_in() - 15
            ));
        }
        return token.access_token();
    }
}
