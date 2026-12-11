package io.geostore.sdk.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

final class LoopbackTls {
    static SSLContext create(Path path) throws Exception {
        Path storePath = path.resolve("test-identity.p12");
        var keytool = Path.of(
            System.getProperty("java.home"),
            "bin",
            "keytool"
        );
        var process =
                new ProcessBuilder(
                    keytool.toString(),
                    "-genkeypair",
                    "-noprompt",
                    "-alias",
                    "local",
                    "-keyalg",
                    "EC",
                    "-dname",
                    "CN=localhost",
                    "-ext",
                    "SAN=dns:localhost",
                    "-storetype",
                    "PKCS12",
                    "-keystore",
                    storePath.toString(),
                    "-storepass",
                    "integration-test"
                )
                        .redirectErrorStream(true)
                        .start();
        String log = new String(
            process.getInputStream().readAllBytes(),
            StandardCharsets.UTF_8
        );
        assertEquals(
            0,
            process.waitFor(),
            log
        );
        char[] password = "integration-test".toCharArray();
        KeyStore store = KeyStore.getInstance(
            storePath.toFile(),
            password
        );
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(
            store,
            password
        );
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var sslContext = SSLContext.getInstance("TLS");
        sslContext.init(
            keys.getKeyManagers(),
            trust.getTrustManagers(),
            null
        );
        return sslContext;
    }
}
