package io.geostore.identity.config;

import com.nimbusds.jose.jwk.RSAKey;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.converter.RsaKeyConverters;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;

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
}
