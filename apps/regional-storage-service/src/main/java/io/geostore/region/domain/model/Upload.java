package io.geostore.region.domain.model;

import java.util.Objects;
import java.util.UUID;

public record Upload(
        UUID ownerId,
        UUID operationId,
        UUID bucketId,
        String key,
        UUID expectedRevision,
        String contentType
) {
    public Upload {
        Objects.requireNonNull(ownerId);
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(bucketId);
        if (key == null || key.isEmpty() || key.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("An object key is required");
        }
        if (contentType == null || contentType.isBlank()) {
            contentType = "application/octet-stream";
        }
    }
}
