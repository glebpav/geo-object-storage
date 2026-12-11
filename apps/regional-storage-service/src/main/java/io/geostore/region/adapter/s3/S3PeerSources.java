package io.geostore.region.adapter.s3;

import io.geostore.region.application.boundary.PeerObjectSource;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

@Component
public class S3PeerSources implements PeerObjectSource {
    private record Source(S3Client client, String bucket) {}

    private final Map<String, Source> sources = new HashMap<>();

    public S3PeerSources(
        @Value("${PLACEMENT_SOURCES_FILE}") Path sourcesFile,
        @Value("${AWS_REGION:us-east-1}") String signingRegion
    )
            throws IOException {
        for (String line : Files.readAllLines(sourcesFile)) {
            String[] values = line.split(
                "\\t",
                -1
            );
            if (values.length != 5 || sources.containsKey(values[0])) {
                throw new IllegalArgumentException("Invalid region storage source configuration");
            }
            var s3Client =
                    S3Client.builder()
                            .endpointOverride(URI.create(values[1]))
                            .region(Region.of(signingRegion))
                            .forcePathStyle(true)
                            .credentialsProvider(
                                    StaticCredentialsProvider.create(
                                            AwsBasicCredentials.create(
                                                values[3],
                                                values[4]
                                            )))
                            .build();
            sources.put(
                values[0],
                new Source(
                    s3Client,
                    values[2]
                )
            );
        }
    }

    @Override
    public InputStream open(
        String region,
        String physicalKey
    ) {
        var source = sources.get(region);
        if (source == null) {
            throw new IllegalArgumentException("Unknown source region");
        }
        return source.client().getObject(r -> r.bucket(source.bucket()).key(physicalKey));
    }

    @PreDestroy
    void close() {
        sources.values().forEach(source -> source.client().close());
    }
}
