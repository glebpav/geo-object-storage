package io.geostore.control.domain.model.links;

import java.time.Instant;
import java.util.UUID;

public record DownloadGrant(
        UUID bucketId,
        String key,
        UUID revisionId,
        UUID ownerId,
        long generation,
        boolean publicRead,
        Instant expiresAt
) {}
