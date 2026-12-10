package io.geostore.control.domain.model;

import java.util.Objects;
import java.util.UUID;

public record FirstCopy(
        UUID ownerId,
        UUID operationId,
        UUID bucketId,
        String key,
        UUID expectedRevision,
        UUID representationId,
        String physicalKey,
        long sourceSize,
        String contentType,
        String checksum,
        String profile,
        long encodedLength,
        String encodedChecksum
) {
    public FirstCopy {
        Objects.requireNonNull(ownerId);
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(bucketId);
        Objects.requireNonNull(representationId);
        if (key == null || key.isEmpty() || key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1024
                || key.indexOf(0) >= 0 || physicalKey == null || physicalKey.isBlank()
                || sourceSize < 0 || encodedLength != sourceSize || !"NONE".equals(profile)
                || contentType == null || contentType.isBlank() || checksum == null
                || !checksum.matches("[0-9a-f]{64}") || !checksum.equals(encodedChecksum)) {
            throw new IllegalArgumentException("Invalid first representation");
        }
    }
}
