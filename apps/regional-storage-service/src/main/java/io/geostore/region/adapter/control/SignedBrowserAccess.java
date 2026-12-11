package io.geostore.region.adapter.control;

import io.geostore.region.application.boundary.BrowserAccess;
import io.geostore.region.domain.model.BrowserGrant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class SignedBrowserAccess implements BrowserAccess {
    private final JwtDecoder jwtDecoder;
    private final String audience;

    public SignedBrowserAccess(
        @Value("${CONTROL_URL}") String controlUrl,
        @Value("${REGION_ID}") String regionId
    ) {
        this.audience = "geo-region:" + regionId;
        var decoder =
                NimbusJwtDecoder.withJwkSetUri(controlUrl + "/public/v1/link-keys")
                        .jwsAlgorithm(SignatureAlgorithm.RS256)
                        .validateType(false)
                        .build();
        decoder.setJwtValidator(
                new DelegatingOAuth2TokenValidator<>(
                    new JwtIssuerValidator("geo-storage-links"),
                    new JwtTimestampValidator(Duration.ZERO)
                ));
        this.jwtDecoder = decoder;
    }

    @Override
    public BrowserGrant verify(String ticket) {
        try {
            Jwt jwt = jwtDecoder.decode(ticket);
            if (!"route+jwt".equals(jwt.getHeaders().get("typ"))
                    || !"GET".equals(jwt.getClaimAsString("method"))
                    || !List.of(audience).equals(jwt.getAudience())
                    || jwt.getExpiresAt() == null
                    || !Instant.now().isBefore(jwt.getExpiresAt())
                    || jwt.getIssuedAt() == null
                    || jwt.getIssuedAt().isAfter(Instant.now())) {
                throw new IllegalArgumentException("Invalid route ticket");
            }
            boolean publicRead = Boolean.TRUE.equals(jwt.getClaim("publicRead"));
            String key = jwt.getClaimAsString("key");
            if (key == null || key.isEmpty()) {
                throw new IllegalArgumentException("Invalid route key");
            }
            return new BrowserGrant(
                publicRead ? null : UUID.fromString(jwt.getSubject()),
                UUID.fromString(jwt.getClaimAsString("bucketId")),
                key,
                UUID.fromString(jwt.getClaimAsString("revisionId")),
                publicRead ? 0L : ((Number) jwt.getClaim("generation")).longValue(),
                publicRead,
                jwt.getExpiresAt(),
                jwt.getId() == null
                        ? UUID.nameUUIDFromBytes(ticket.getBytes(java.nio.charset.StandardCharsets.US_ASCII))
                        : UUID.fromString(jwt.getId()),
                jwt.hasClaim("originRegion") ? jwt.getClaimAsString("originRegion")
                        : audience.substring("geo-region:".length())
            );
        } catch (RuntimeException invalid) {
            throw new AccessDeniedException("Link unavailable");
        }
    }
}
