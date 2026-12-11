package io.geostore.identity.config;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.converter.RsaKeyConverters;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;

@Configuration(proxyBeanMethods = false)
public class IdentityKeys {
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    RSAKey signingKey(IdentitySettings identitySettings) throws Exception {
        try (var input = Files.newInputStream(identitySettings.signingFile())) {
            var privateKey = (RSAPrivateCrtKey) RsaKeyConverters.pkcs8().convert(input);
            if (privateKey == null || privateKey.getModulus().bitLength() < 2048) {
                throw new IllegalArgumentException("Signing requires an RSA private key of at least 2048 bits");
            }
            var publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(
                    new RSAPublicKeySpec(
                        privateKey.getModulus(),
                        privateKey.getPublicExponent()
                    )
            );
            return new RSAKey.Builder(publicKey)
                    .privateKey(privateKey)
                    .keyIDFromThumbprint()
                    .build();
        }
    }

    @Bean
    JWKSet verificationKeys(
        RSAKey rsaKey,
        @Value("${IDENTITY_VERIFICATION_KEYS_DIR:#{null}}") Path publicKeyDirectory
    ) throws Exception {
        var keys = new LinkedHashMap<String, JWK>();
        keys.put(
            rsaKey.getKeyID(),
            rsaKey.toPublicJWK()
        );
        if (publicKeyDirectory != null) {
            try (var files = Files.list(publicKeyDirectory)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".pem")).sorted().toList()) {
                    try (var input = Files.newInputStream(file)) {
                        var publicKey = RsaKeyConverters.x509().convert(input);
                        if (publicKey == null || publicKey.getModulus().bitLength() < 2048) {
                            throw new IllegalArgumentException("Verification requires an RSA public key of at least 2048 bits");
                        }
                        var key = new RSAKey.Builder(publicKey).keyIDFromThumbprint().build();
                        keys.putIfAbsent(
                            key.getKeyID(),
                            key
                        );
                    }
                }
            }
        }
        return new JWKSet(new ArrayList<>(keys.values()));
    }
}
