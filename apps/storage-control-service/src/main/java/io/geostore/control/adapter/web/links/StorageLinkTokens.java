package io.geostore.control.adapter.web.links;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.*;

import io.geostore.control.application.boundary.links.LinkSigner;
import io.geostore.control.domain.model.links.DownloadGrant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.nio.file.*;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.*;
import java.time.Instant;
import java.util.*;

@Component
public class StorageLinkTokens implements LinkSigner {
    private static final String ISSUER = "geo-storage-links";
    private final RSAKey rsaKey;

    public StorageLinkTokens(
            @Value("${LINK_SIGNING_KEY_FILE:/run/secrets/link-signing.pem}") Path keyFile)
            throws Exception {
        String pem =
                Files.readString(keyFile)
                        .replace(
                            "-----BEGIN PRIVATE KEY-----",
                            ""
                        )
                        .replace(
                            "-----END PRIVATE KEY-----",
                            ""
                        )
                        .replaceAll(
                            "\\s+",
                            ""
                        );
        var factory = KeyFactory.getInstance("RSA");
        var privateKey =
                (RSAPrivateCrtKey)
                        factory.generatePrivate(
                                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        if (privateKey.getModulus().bitLength() < 2048) {
            throw new IllegalArgumentException("Signing RSA key must have at least 2048 bits");
        }
        var publicKey =
                (RSAPublicKey)
                        factory.generatePublic(
                                new RSAPublicKeySpec(
                                    privateKey.getModulus(),
                                    privateKey.getPublicExponent()
                                ));
        this.rsaKey =
                new RSAKey.Builder(publicKey).privateKey(privateKey).keyIDFromThumbprint().build();
    }

    public Map<String, Object> publicKeys() {
        return new JWKSet(rsaKey.toPublicJWK()).toJSONObject();
    }

    public String signLink(DownloadGrant grant) {
        return sign(
            grant,
            "share+jwt",
            "geo-links",
            null,
            grant.expiresAt()
        );
    }

    public String signRoute(
        DownloadGrant grant,
        String region,
        String originRegion
    ) {
        Instant routeEnd = Instant.now().plusSeconds(60);
        return sign(
            grant,
            "route+jwt",
            "geo-region:" + region,
            originRegion,
            routeEnd.isBefore(grant.expiresAt()) ? routeEnd : grant.expiresAt()
        );
    }

    private String sign(
        DownloadGrant grant,
        String type,
        String audience,
        String originRegion,
        Instant end
    ) {
        var claims =
                new JWTClaimsSet.Builder()
                        .issuer(ISSUER)
                        .audience(audience)
                        .issueTime(new Date())
                        .expirationTime(Date.from(end))
                        .claim(
                            "method",
                            "GET"
                        )
                        .claim(
                            "bucketId",
                            grant.bucketId().toString()
                        )
                        .claim(
                            "key",
                            grant.key()
                        )
                        .claim(
                            "revisionId",
                            grant.revisionId().toString()
                        )
                        .claim(
                            "publicRead",
                            grant.publicRead()
                        );
        if (originRegion != null) {
            claims.jwtID(UUID.randomUUID().toString()).claim(
                    "originRegion",
                    originRegion
            );
        }
        if (!grant.publicRead()) {
            claims.subject(grant.ownerId().toString()).claim(
                "generation",
                grant.generation()
            );
        }
        var token =
                new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                                .keyID(rsaKey.getKeyID())
                                .type(new JOSEObjectType(type))
                                .build(),
                    claims.build()
                );
        try {
            token.sign(new RSASSASigner(rsaKey));
            return token.serialize();
        } catch (JOSEException failure) {
            throw new IllegalStateException(
                "Signing unavailable",
                failure
            );
        }
    }

    public DownloadGrant verifyLink(String token) {
        try {
            var parsed = SignedJWT.parse(token);
            var header = parsed.getHeader();
            if (!JWSAlgorithm.RS256.equals(header.getAlgorithm())
                    || !new JOSEObjectType("share+jwt").equals(header.getType())
                    || !rsaKey.getKeyID().equals(header.getKeyID())
                    || !parsed.verify(new RSASSAVerifier(rsaKey.toRSAPublicKey()))) {
                throw new IllegalArgumentException();
            }
            var claims = parsed.getJWTClaimsSet();
            if (!ISSUER.equals(claims.getIssuer())
                    || !"GET".equals(claims.getStringClaim("method"))
                    || !List.of("geo-links").equals(claims.getAudience())
                    || claims.getIssueTime() == null
                    || claims.getIssueTime().toInstant().isAfter(Instant.now())
                    || !Instant.now().isBefore(claims.getExpirationTime().toInstant())) {
                throw new IllegalArgumentException();
            }
            return new DownloadGrant(
                UUID.fromString(claims.getStringClaim("bucketId")),
                claims.getStringClaim("key"),
                UUID.fromString(claims.getStringClaim("revisionId")),
                UUID.fromString(claims.getSubject()),
                claims.getLongClaim("generation"),
                false,
                claims.getExpirationTime().toInstant()
            );
        } catch (Exception invalid) {
            throw new AccessDeniedException("Link unavailable");
        }
    }
}
