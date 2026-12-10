package io.geostore.region.domain.model;

import java.util.UUID;

public record VerifiedUpload(
        Upload upload,
        UUID representationId,
        String physicalKey,
        long sourceSize,
        String checksum
) {}
