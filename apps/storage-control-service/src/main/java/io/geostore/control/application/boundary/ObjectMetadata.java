package io.geostore.control.application.boundary;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ObjectMetadata {
    record Metadata(
            String key,
            UUID revisionId,
            long sourceSize,
            String contentType,
            String checksum,
            Instant publishedAt) {}

    record Entry(String key, UUID revisionId, long sourceSize, Instant publishedAt) {}

    record Page(List<Entry> items, String nextCursor) {}

    Metadata stat(
        UUID bucketId,
        UUID subjectId,
        String key
    );

    Page list(
        UUID bucketId,
        UUID subjectId,
        String prefix,
        String cursor,
        int limit
    );
}
