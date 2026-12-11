package io.geostore.region.domain.model;

import java.util.UUID;

public record PlacementAttempt(
        UUID stepId,
        UUID planId,
        UUID revisionId,
        long attemptNo,
        String kind,
        String targetRegion,
        String sourceRegion,
        String sourcePhysicalKey,
        String sourceProfile,
        long sourceSize,
        String checksum,
        String targetProfile,
        UUID representationId,
        String physicalKey,
        boolean done
) {}
