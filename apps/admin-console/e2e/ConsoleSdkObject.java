import io.geostore.sdk.StorageClient;
import io.geostore.sdk.auth.AccessTokenProvider;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.UUID;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Exercise the public SDK with a short-lived bearer supplied by the local acceptance runner. */
class ConsoleSdkObject {
    public static void main(String[] args) throws Exception {
        var trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(
            null,
            null
        );
        try (var input = Files.newInputStream(Path.of(args[1]))) {
            trust.setCertificateEntry(
                "demo",
                CertificateFactory.getInstance("X.509").generateCertificate(input)
            );
        }
        var manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        manager.init(trust);
        var tls = SSLContext.getInstance("TLS");
        tls.init(
            null,
            manager.getTrustManagers(),
            null
        );
        var httpClient =
                HttpClient.newBuilder()
                        .sslContext(tls)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
        var credentials =
                new AccessTokenProvider() {
                    public String accessToken() {
                        return System.getenv("CONSOLE_E2E_ACCESS");
                    }

                    public void invalidate(String rejected) {
                        throw new IllegalStateException("Acceptance token expired");
                    }
                };
        boolean upload = args[0].equals("put");
        try (var sdk =
                new StorageClient(
                    URI.create("https://localhost:18443"),
                    upload ? "A" : "B",
                    httpClient,
                    credentials,
                    Duration.ofSeconds(40)
                )) {
            UUID bucket = UUID.fromString(args[2]);
            var path = Path.of(args[4]);
            if (upload) {
                System.out.println(
                        sdk.put(
                            bucket,
                            args[3],
                            path,
                            "application/octet-stream"
                        ).revisionId());
            } else if ("link".equals(args[0])) {
                var link = sdk.issueDownloadLink(
                    bucket,
                    args[3],
                    Duration.ofMinutes(1)
                );
                if (!"https".equals(link.url().getScheme()) || !link.url().getPath().startsWith("/s/")
                        || !link.expiresAt().isAfter(java.time.Instant.now())) {
                    throw new AssertionError("SDK issued an invalid download link");
                }
                System.out.println(link.revisionId());
            } else if ("download".equals(args[0])) {
                sdk.downloadTo(
                    bucket,
                    args[3],
                    path
                );
                System.out.println(sdk.stat(
                    bucket,
                    args[3]
                ).revisionId());
            } else {
                try (var download = sdk.get(
                    bucket,
                    args[3]
                )) {
                    var digest = MessageDigest.getInstance("SHA-256");
                    if (!MessageDigest.isEqual(
                        digest.digest(download.input().readAllBytes()),
                        digest.digest(Files.readAllBytes(path))
                    )) {
                        throw new AssertionError("SDK download differs from upload");
                    }
                    System.out.println(download.revisionId());
                }
            }
        }
    }
}
