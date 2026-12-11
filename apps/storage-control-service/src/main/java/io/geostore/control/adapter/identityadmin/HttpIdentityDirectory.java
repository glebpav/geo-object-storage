package io.geostore.control.adapter.identityadmin;

import io.geostore.control.application.boundary.identityadmin.IdentityDirectory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

@Component
public class HttpIdentityDirectory implements IdentityDirectory {
    private final RestClient restClient;
    private final UUID clientId;
    private final Path secretFile;
    private Access cached;

    public HttpIdentityDirectory(
        @Value("${IDENTITY_URL}") String address,
        @Value("${SERVICE_CLIENT_ID}") UUID clientId,
        @Value("${SERVICE_CLIENT_SECRET_FILE}") Path secretFile
    ) {
        this.restClient = RestClient.builder().baseUrl(address).build();
        this.clientId = clientId;
        this.secretFile = secretFile;
    }

    private record Access(String value, Instant expiresAt) {
        @Override
        public String toString() {
            return "Access[expiresAt=" + expiresAt + "]";
        }
    }

    private record Accounts(List<Account> items) {}

    private record TokenBody(String access_token, long expires_in) {
        @Override
        public String toString() {
            return "TokenBody[expiresIn=" + expires_in + "]";
        }
    }

    private synchronized String token(boolean renew) {
        Instant now = Instant.now();
        if (!renew && cached != null && now.plusSeconds(15).isBefore(cached.expiresAt()))
            return cached.value();
        var form = new LinkedMultiValueMap<String, String>();
        form.add(
            "grant_type",
            "client_credentials"
        );
        form.add(
            "audience",
            "geo-identity"
        );
        String secret;
        try {
            secret = Files.readString(secretFile).stripTrailing();
        } catch (IOException e) {
            throw new IllegalStateException(
                "Cannot read control service credential",
                e
            );
        }
        var token =
                restClient
                        .post()
                        .uri("/oauth2/token")
                        .headers(headers -> headers.setBasicAuth(
                            clientId.toString(),
                            secret
                        ))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form)
                        .retrieve()
                        .body(TokenBody.class);
        if (token == null || token.access_token() == null || token.expires_in() <= 0) {
            throw new IllegalStateException("Invalid Identity Service token response");
        }
        cached = new Access(
            token.access_token(),
            now.plusSeconds(token.expires_in())
        );
        return cached.value();
    }

    private <T> T authenticated(Function<String, T> operation) {
        try {
            return operation.apply(token(false));
        } catch (RestClientResponseException error) {
            if (!error.getStatusCode().equals(HttpStatus.UNAUTHORIZED)) throw error;
            return operation.apply(token(true));
        }
    }

    @Override
    public List<Account> accounts() {
        var response =
                authenticated(
                        access ->
                                restClient
                                        .get()
                                        .uri("/v1/clients")
                                        .headers(h -> h.setBearerAuth(access))
                                        .retrieve()
                                        .body(Accounts.class));
        if (response == null) throw new IllegalStateException("Missing Identity Service response");
        return response.items();
    }

    @Override
    public Issued register(Registration registration) {
        return authenticated(
                access ->
                        restClient
                                .post()
                                .uri("/v1/clients")
                                .contentType(MediaType.APPLICATION_JSON)
                                .headers(h -> h.setBearerAuth(access))
                                .body(registration)
                                .retrieve()
                                .body(Issued.class));
    }

    @Override
    public Issued issue(
        UUID clientId,
        UUID requestId
    ) {
        return authenticated(
                access ->
                        restClient
                                .post()
                                .uri(
                                    "/v1/clients/{id}/credentials",
                                    clientId
                                )
                                .contentType(MediaType.APPLICATION_JSON)
                                .headers(h -> h.setBearerAuth(access))
                                .body(java.util.Map.of(
                                    "requestId",
                                    requestId
                                ))
                                .retrieve()
                                .body(Issued.class));
    }

    @Override
    public Issued replace(
        UUID clientId,
        UUID credentialId
    ) {
        return authenticated(
                access ->
                        restClient
                                .post()
                                .uri(
                                    "/v1/clients/{id}/credentials/{credential}/replacement",
                                    clientId,
                                    credentialId
                                )
                                .headers(h -> h.setBearerAuth(access))
                                .retrieve()
                                .body(Issued.class));
    }

    @Override
    public void disable(
        UUID clientId,
        UUID credentialId
    ) {
        authenticated(
                access ->
                        restClient
                                .delete()
                                .uri(
                                    "/v1/clients/{id}/credentials/{credential}",
                                    clientId,
                                    credentialId
                                )
                                .headers(h -> h.setBearerAuth(access))
                                .retrieve()
                                .toBodilessEntity());
    }
}
