package io.geostore.identity.config;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import io.geostore.identity.adapter.web.JwtTokenIssuer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jwt.JwtException;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SigningKeyRotationTest {
    @Test
    void freshVerifiersAcceptBothGenerationsDuringPlannedRotation(@TempDir Path directory) throws Exception {
        var identityKeys = new IdentityKeys();
        var old = new RSAKeyGenerator(2048).keyIDFromThumbprint(true).generate();
        var next = new RSAKeyGenerator(2048).keyIDFromThumbprint(true).generate();
        var identitySettings = mock(IdentitySettings.class);
        when(identitySettings.issuer()).thenReturn(URI.create("https://identity.test"));
        Clock clock = Clock.systemUTC();
        var oldToken = token(
            old,
            identitySettings,
            clock
        );
        Files.writeString(
            directory.resolve("next.pem"),
            publicPem(next)
        );
        var before = identityKeys.verificationKeys(
            old,
            directory
        );
        assertThat(before.getKeys()).extracting(JWK::getKeyID)
                .containsExactlyInAnyOrder(
                    old.getKeyID(),
                    next.getKeyID()
                );
        Files.writeString(
            directory.resolve("old.pem"),
            publicPem(old)
        );
        var overlap = identityKeys.verificationKeys(
            next,
            directory
        );
        assertThat(overlap.getKeys()).hasSize(2).noneMatch(JWK::isPrivate);
        var security = new IdentitySecurity();
        var decoder = security.jwtDecoder(
            overlap,
            identitySettings,
            clock
        );
        var newToken = token(
            next,
            identitySettings,
            clock
        );
        assertThat(decoder.decode(oldToken).getHeaders()).containsEntry(
            "kid",
            old.getKeyID()
        );
        assertThat(decoder.decode(newToken).getHeaders()).containsEntry(
            "kid",
            next.getKeyID()
        );
        Files.delete(directory.resolve("old.pem"));
        var retired = security.jwtDecoder(
            identityKeys.verificationKeys(
                next,
                directory
            ),
            identitySettings,
            clock
        );
        assertThatThrownBy(() -> retired.decode(oldToken)).isInstanceOf(JwtException.class);
        assertThat(retired.decode(newToken).getSubject()).isNotBlank();
    }

    private static String token(
        RSAKey key,
        IdentitySettings identitySettings,
        Clock clock
    ) {
        return new JwtTokenIssuer(
            key,
            identitySettings,
            clock
        ).issue(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "geo-identity"
        ).value();
    }

    private static String publicPem(RSAKey key) throws Exception {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(key.toRSAPublicKey().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }
}
