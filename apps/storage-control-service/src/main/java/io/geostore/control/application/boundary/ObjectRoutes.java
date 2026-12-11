package io.geostore.control.application.boundary;

import java.util.List;
import java.util.UUID;

public interface ObjectRoutes {
    record Replica(
            String regionId,
            String endpoint,
            UUID representationId,
            String physicalKey,
            String profile,
            long encodedLength,
            String encodedChecksum) {}

    record Route(
            UUID bucketId,
            String key,
            UUID revisionId,
            long catalogRevision,
            boolean deleted,
            long sourceSize,
            String contentType,
            String checksum,
            List<Replica> replicas,
            UUID barrierId) {}

    Route read(
        UUID bucketId,
        String key,
        UUID barrierId
    );
}
