package io.geostore.policy.adapter.control;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

public final class PolicyAccessToken {
    private final RestClient identityRestClient;
    private final UUID clientId;
    private final Path clientSecretFile;
    private final Clock clock;
    private String token;
    private Instant renewAt = Instant.MIN;

    public PolicyAccessToken(
        RestClient identityRestClient,
        UUID clientId,
        Path clientSecretFile,
        Clock clock
    ) {
        this.identityRestClient = identityRestClient;
        this.clientId = clientId;
        this.clientSecretFile = clientSecretFile;
        this.clock = clock;
    }

    public synchronized String current() {
        Instant now = clock.instant();
        if (now.isBefore(renewAt)) {
            return token;
        }
        var form = new LinkedMultiValueMap<String, String>();
        form.add(
            "grant_type",
            "client_credentials"
        );
        form.add(
            "audience",
            "geo-internal"
        );
        String secret;
        try {
            secret = Files.readString(clientSecretFile).stripTrailing();
        } catch (IOException e) {
            throw new UncheckedIOException(
                "Unable to load policy service credential",
                e
            );
        }
        var issued = identityRestClient.post().uri("/oauth2/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .headers(headers -> headers.setBasicAuth(
                    clientId.toString(),
                    URLEncoder.encode(
                        secret,
                        StandardCharsets.UTF_8
                    )
                ))
                .body(form).retrieve().body(Issued.class);
        if (issued == null || issued.accessToken() == null || issued.accessToken().isBlank()
                || !"Bearer".equalsIgnoreCase(issued.tokenType()) || issued.expiresIn() <= 0) {
            throw new IllegalStateException("Invalid token response");
        }
        token = issued.accessToken();
        renewAt = now.plusSeconds(issued.expiresIn() - Math.min(
            30,
            issued.expiresIn() / 4
        ));
        return token;
    }

    public synchronized void invalidate(String rejected) {
        if (java.util.Objects.equals(
            rejected,
            token
        )) {
            renewAt = Instant.MIN;
        }
    }

    private record Issued(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("token_type") String tokenType
    ) {
    }
}
