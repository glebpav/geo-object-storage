package io.geostore.region.application.boundary;

import java.util.UUID;

public interface PermissionsSource {
    PermissionsProjection.Snapshot load(UUID bucketId);
}
