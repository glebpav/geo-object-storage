package com.diploma.storage.probes;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Supplier;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.S3Exception;

public final class ObjectStoreProbe {
    private static final String BUCKET = "physical-objects";

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        String key = "stage02-probe/" + UUID.fromString(args[1]);
        byte[] original = new byte[5 * 1024 * 1024 + 231];
        new Random(42).nextBytes(original);
        try (var store = connect("b", "b")) {
            if (mode.equals("prepare")) {
                store.putObject(
                        request -> request.bucket(BUCKET).key(key),
                        RequestBody.fromBytes(original)
                );
                return;
            }
            if (!mode.equals("verify")) {
                throw new IllegalArgumentException(mode);
            }
            require(store.headObject(r -> r.bucket(BUCKET).key(key)).contentLength() == original.length,
                    "HEAD length after container recreation");
            var bytes = store.getObjectAsBytes(r -> r.bucket(BUCKET).key(key)).asByteArray();
            require(Arrays.equals(bytes, original), "read after recreation");
            var range = store.getObjectAsBytes(r -> r.bucket(BUCKET).key(key).range("bytes=7-13"));
            require(range.response().sdkHttpResponse().statusCode() == 206, "206 range");
            require(Arrays.equals(range.asByteArray(), Arrays.copyOfRange(original, 7, 14)), "range bytes");
            expectError(416, () -> store.getObjectAsBytes(r -> r.bucket(BUCKET).key(key).range("bytes=9000000-")));
            for (String other : List.of("a", "c")) {
                try (var remote = connect(other, other)) {
                    expectError(404, () -> remote.headObject(r -> r.bucket(BUCKET).key(key)));
                }
            }
            try (var unauthorized = connect("b", "a")) {
                expectError(403, () -> unauthorized.headObject(r -> r.bucket(BUCKET).key(key)));
            }
            multipart(store, key + "/multipart", original);
            store.deleteObject(r -> r.bucket(BUCKET).key(key));
            store.deleteObject(r -> r.bucket(BUCKET).key(key));
            expectError(404, () -> store.headObject(r -> r.bucket(BUCKET).key(key)));
            System.out.printf("S3 contract OK: %,d bytes, SHA-256 %s%n",
                    original.length, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        }
    }

    private static void multipart(
            S3Client store,
            String key,
            byte[] bytes
    ) {
        String upload = store.createMultipartUpload(r -> r.bucket(BUCKET).key(key)).uploadId();
        int split = 5 * 1024 * 1024;
        var first = uploadPart(store, key, upload, 1, Arrays.copyOf(bytes, split));
        var last = uploadPart(store, key, upload, 2, Arrays.copyOfRange(bytes, split, bytes.length));
        var listed = store.listParts(r -> r.bucket(BUCKET).key(key).uploadId(upload)).parts();
        require(listed.size() == 2 && listed.getFirst().eTag().equals(first.eTag())
                && listed.getLast().eTag().equals(last.eTag()), "multipart receipts");
        store.completeMultipartUpload(r -> r.bucket(BUCKET).key(key).uploadId(upload)
                .multipartUpload(parts -> parts.parts(first, last)));
        require(Arrays.equals(bytes, store.getObjectAsBytes(r -> r.bucket(BUCKET).key(key)).asByteArray()),
                "assembled bytes");
        store.deleteObject(r -> r.bucket(BUCKET).key(key));
        String abandoned = store.createMultipartUpload(r -> r.bucket(BUCKET).key(key)).uploadId();
        uploadPart(store, key, abandoned, 1, new byte[]{1, 2, 3});
        store.abortMultipartUpload(r -> r.bucket(BUCKET).key(key).uploadId(abandoned));
        expectError(404, () -> store.listParts(r -> r.bucket(BUCKET).key(key).uploadId(abandoned)));
    }

    private static CompletedPart uploadPart(
            S3Client store,
            String key,
            String upload,
            int number,
            byte[] bytes
    ) {
        var response = store.uploadPart(r -> r.bucket(BUCKET).key(key).uploadId(upload).partNumber(number),
                RequestBody.fromBytes(bytes));
        return CompletedPart.builder().partNumber(number).eTag(response.eTag()).build();
    }

    private static S3Client connect(
            String region,
            String credentialRegion
    ) throws Exception {
        var secret = Files.readString(Path.of("/run/secrets/" + credentialRegion)).strip();
        var credentials = AwsBasicCredentials.create("region-" + credentialRegion, secret);
        return S3Client.builder()
                .region(Region.US_EAST_1)
                .endpointOverride(URI.create("http://s3-" + region + ":8333"))
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(credentials))
                .build();
    }

    private static void expectError(
            int status,
            Supplier<?> operation
    ) {
        try {
            operation.get();
        } catch (S3Exception error) {
            require(error.statusCode() == status, "expected HTTP " + status + " but got " + error.statusCode());
            return;
        }
        throw new AssertionError("Expected S3 error " + status);
    }

    private static void require(
            boolean condition,
            String description
    ) {
        if (!condition) {
            throw new AssertionError(description);
        }
    }
}
