package io.geostore.region.adapter.s3;

import io.geostore.region.application.boundary.ObjectStore;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;

@Configuration
public class S3StorageConfiguration {
    @Bean
    S3Client regionalS3Client(
        @Value("${S3_ENDPOINT}") URI endpoint,
        @Value("${AWS_REGION:us-east-1}") String signingRegion
    ) {
        return S3Client.builder()
                .endpointOverride(endpoint)
                .region(Region.of(signingRegion))
                .credentialsProvider(EnvironmentVariableCredentialsProvider.create())
                .forcePathStyle(true)
                .build();
    }

    @Bean
    ObjectStore regionalObjectStore(
        S3Client s3Client,
        @Value("${S3_BUCKET}") String bucket
    ) {
        return new S3ObjectStore(
            s3Client,
            bucket
        );
    }
}
