package io.geostore.region.application.boundary;

import java.util.List;
import java.util.UUID;

public interface PermissionsProjection {
    record Event(UUID bucketId, UUID subjectId, String role, long revision, String action) {}
    record Grant(UUID subjectId, String role) {}
    record Snapshot(UUID bucketId, long revision, List<Grant> grants) {}

    boolean apply(Event event);
    void replace(Snapshot snapshot);
}
