package io.geostore.region.domain.model;

import java.time.Instant;
import java.util.UUID;

public record BrowserGrant(
        UUID ownerId,
        UUID bucketId,
        String key,
        UUID revisionId,
        long generation,
        boolean publicRead,
        Instant expiresAt,
        UUID logicalReadId,
        String originRegion
) {}
