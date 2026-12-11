package io.geostore.control.application.usecase.bucket;

import io.geostore.control.application.boundary.PermissionSnapshots;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReadPermissionSnapshotUseCase {
    private final PermissionSnapshots permissionSnapshots;

    public ReadPermissionSnapshotUseCase(PermissionSnapshots permissionSnapshots) {
        this.permissionSnapshots = permissionSnapshots;
    }

    public PermissionSnapshots.Snapshot execute(UUID bucketId) {
        return permissionSnapshots.read(bucketId);
    }
}
