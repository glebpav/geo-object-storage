package io.geostore.region.domain.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CatalogRecord(
        UUID bucketId,
        String key,
        UUID revisionId,
        long catalogRevision,
        boolean deleted,
        long sourceSize,
        String contentType,
        String checksum,
        List<Replica> replicas,
        UUID barrierId
) {
    public CatalogRecord {
        replicas = replicas == null ? List.of() : List.copyOf(replicas);
    }

    public record Replica(
            String regionId,
            String endpoint,
            UUID representationId,
            String physicalKey,
            String profile,
            long encodedLength,
            String encodedChecksum
    ) {}
}
