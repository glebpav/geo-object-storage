package io.geostore.region.adapter.s3;

import io.geostore.region.application.boundary.ObjectStore;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HexFormat;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

public final class S3ObjectStore implements ObjectStore {
    private final S3Client s3Client;
    private final String bucket;

    public S3ObjectStore(
            S3Client s3Client,
            String bucket
    ) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @Override
    public void putVerified(
            String physicalKey,
            Path source,
            long size,
            String checksumHex
    ) {
        String checksum = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(checksumHex));
        s3Client.putObject(
                request -> request.bucket(bucket).key(physicalKey).checksumSHA256(checksum),
                RequestBody.fromFile(source)
        );
        var receipt = s3Client.headObject(request -> request.bucket(bucket).key(physicalKey));
        if (receipt.contentLength() != size) {
            throw new IllegalStateException("Length of stored representation differs from source");
        }
    }

    @Override
    public void remove(String physicalKey) {
        s3Client.deleteObject(request -> request.bucket(bucket).key(physicalKey));
    }
}
