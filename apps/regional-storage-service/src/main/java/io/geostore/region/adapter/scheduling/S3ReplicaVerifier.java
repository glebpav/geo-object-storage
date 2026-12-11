package io.geostore.region.adapter.scheduling;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumType;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.util.Base64;
import java.util.HexFormat;

@Component
public class S3ReplicaVerifier {
    private final S3Client s3Client;
    private final String bucket;

    public S3ReplicaVerifier(
        S3Client s3Client,
        @Value("${S3_BUCKET}") String bucket
    ) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    public String inspect(
        String physicalKey,
        long encodedLength,
        String encodedChecksum
    ) {
        // Distinguish a healthy physical bucket containing no such key from missing/broken
        // infrastructure.
        s3Client.headBucket(req -> req.bucket(bucket));
        try {
            var head =
                    s3Client.headObject(
                            req -> req.bucket(bucket).key(physicalKey).checksumMode("ENABLED"));
            if (head.contentLength() != encodedLength) return "LENGTH_MISMATCH";
            if (head.checksumType() == ChecksumType.FULL_OBJECT && head.checksumSHA256() != null) {
                String expected =
                        Base64.getEncoder()
                                .encodeToString(HexFormat.of().parseHex(encodedChecksum));
                if (!expected.equals(head.checksumSHA256())) return "CHECKSUM_MISMATCH";
            } else {
                // Multipart checksums may be composite. Verify the recorded whole-representation
                // digest.
                try (var bytes = s3Client.getObject(req -> req.bucket(bucket).key(physicalKey))) {
                    java.security.MessageDigest digest =
                            java.security.MessageDigest.getInstance("SHA-256");
                    try (var input = new java.security.DigestInputStream(
                        bytes,
                        digest
                    )) {
                        long actual = input.transferTo(java.io.OutputStream.nullOutputStream());
                        if (actual != encodedLength) return "LENGTH_MISMATCH";
                        if (!HexFormat.of()
                                .formatHex(digest.digest())
                                .equalsIgnoreCase(encodedChecksum)) return "CHECKSUM_MISMATCH";
                    }
                } catch (java.io.IOException | java.security.NoSuchAlgorithmException unreadable) {
                    throw new IllegalStateException(
                        "Object verification was interrupted",
                        unreadable
                    );
                }
            }
            return null;
        } catch (S3Exception failure) {
            if (failure.statusCode() != 404) throw failure;
            s3Client.headBucket(req -> req.bucket(bucket));
            return "MISSING_KEY";
        }
    }
}
