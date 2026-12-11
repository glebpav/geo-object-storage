package io.geostore.region.application.boundary;

import java.util.List;
import java.util.UUID;

public interface PermissionsProjection {
    record Event(
            UUID bucketId,
            UUID subjectId,
            String role,
            long revision,
            String action,
            UUID barrierId,
            Long generation,
            String readMode) {}

    record Grant(UUID subjectId, String role) {}

    record Generation(UUID subjectId, long generation) {}

    record Snapshot(
            UUID bucketId,
            long revision,
            List<Grant> grants,
            List<Generation> generations,
            String readMode) {}

    boolean apply(Event event);

    void replace(Snapshot snapshot);
}
