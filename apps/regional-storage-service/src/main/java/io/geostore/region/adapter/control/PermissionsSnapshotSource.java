package io.geostore.region.adapter.control;

import io.geostore.region.application.boundary.PermissionsProjection.Snapshot;
import io.geostore.region.application.boundary.PermissionsSource;

import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class PermissionsSnapshotSource implements PermissionsSource {
    private final ControlClient controlClient;

    PermissionsSnapshotSource(ControlClient controlClient) {
        this.controlClient = controlClient;
    }

    @Override
    public Snapshot load(UUID bucketId) {
        return controlClient
                .api()
                .get()
                .uri(
                    "/internal/v1/buckets/{id}/permissions",
                    bucketId
                )
                .retrieve()
                .body(Snapshot.class);
    }
}
