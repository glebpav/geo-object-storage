package io.geostore.identity.adapter.web;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import io.geostore.identity.application.boundary.TokenIssuer;
import io.geostore.identity.config.IdentitySettings;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Component
public class JwtTokenIssuer implements TokenIssuer {
    private final JwtEncoder jwtEncoder;
    private final IdentitySettings identitySettings;
    private final Clock clock;
    private final String keyId;

    public JwtTokenIssuer(
        RSAKey rsaKey,
        IdentitySettings identitySettings,
        Clock clock
    ) {
        this.jwtEncoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(rsaKey)));
        this.keyId = rsaKey.getKeyID();
        this.identitySettings = identitySettings;
        this.clock = clock;
    }

    @Override
    public Access issue(
        UUID subject,
        UUID client,
        String audience
    ) {
        var now = clock.instant();
        var claims = JwtClaimsSet.builder()
                .issuer(identitySettings.issuer().toString())
                .subject(subject.toString())
                .audience(List.of(audience))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .id(UUID.randomUUID().toString())
                .claim(
                    "client_id",
                    client.toString()
                )
                .build();
        var headers = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).type("at+jwt").build();
        return new Access(
            jwtEncoder.encode(JwtEncoderParameters.from(
                headers,
                claims
            )).getTokenValue(),
            300
        );
    }
}
