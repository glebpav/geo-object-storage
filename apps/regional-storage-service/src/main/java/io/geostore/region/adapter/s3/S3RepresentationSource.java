package io.geostore.region.adapter.s3;

import io.geostore.region.application.boundary.RepresentationSource;
import io.geostore.region.domain.model.PhysicalReadFailure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.InputStream;

@Component
public class S3RepresentationSource implements RepresentationSource {
    private final S3Client s3Client;
    private final String bucket;

    public S3RepresentationSource(
        S3Client s3Client,
        @Value("${S3_BUCKET}") String bucket
    ) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @Override
    public InputStream open(
        String physicalKey,
        String range
    ) {
        try {
            return s3Client.getObject(
                    request -> request.bucket(bucket).key(physicalKey).range(range));
        } catch (SdkException error) {
            throw new PhysicalReadFailure(
                error instanceof S3Exception s3 && s3.statusCode() == 404,
                error
            );
        }
    }
}
