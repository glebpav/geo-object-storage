package io.geostore.region.adapter.control;

import static org.assertj.core.api.Assertions.*;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class SignedBrowserAccessTest {
    @Test
    void trustsOnlyCurrentTicketsSignedForThisRegion() throws Exception {
        var key = new RSAKeyGenerator(2048).keyID("test").generate();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/public/v1/link-keys", exchange -> {
            byte[] keys = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,keys.length);
            try (var body = exchange.getResponseBody()) { body.write(keys); }
        });
        server.start();
        try {
            var access = new SignedBrowserAccess("http://127.0.0.1:" + server.getAddress().getPort(),"B");
            assertThat(access.verify(ticket(key,"B",30)).key()).isEqualTo("folder/a");
            assertThatThrownBy(() -> access.verify(ticket(key,"C",30))).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> access.verify(ticket(key,"B",-1))).isInstanceOf(AccessDeniedException.class);
        } finally {
            server.stop(0);
        }
    }

    private static String ticket(RSAKey key,String region,int ttl) throws JOSEException {
        var now = Instant.now();
        var claims = new JWTClaimsSet.Builder().issuer("geo-storage-links").audience("geo-region:"+region)
                .issueTime(Date.from(now.minusSeconds(2))).expirationTime(Date.from(now.plusSeconds(ttl)))
                .subject(UUID.randomUUID().toString()).claim("bucketId",UUID.randomUUID().toString())
                .claim("key","folder/a").claim("revisionId",UUID.randomUUID().toString())
                .claim("method","GET").claim("generation",0L).build();
        var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(new JOSEObjectType("route+jwt")).keyID("test").build(),claims);
        token.sign(new RSASSASigner(key));
        return token.serialize();
    }
}
