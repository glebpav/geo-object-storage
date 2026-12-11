package io.geostore.control.application.boundary;

import java.util.List;
import java.util.UUID;

public interface PermissionSnapshots {
    record Grant(UUID subjectId, String role) {}

    record Generation(UUID subjectId, long generation) {}

    record Snapshot(
            UUID bucketId,
            long revision,
            List<Grant> grants,
            List<Generation> generations,
            String readMode) {}

    Snapshot read(UUID bucketId);
}
