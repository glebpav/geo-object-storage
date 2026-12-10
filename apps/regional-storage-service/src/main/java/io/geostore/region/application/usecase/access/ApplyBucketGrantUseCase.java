package io.geostore.region.application.usecase.access;

import io.geostore.region.application.boundary.PermissionsProjection;
import io.geostore.region.application.boundary.PermissionsSource;
import org.springframework.stereotype.Service;

@Service
public class ApplyBucketGrantUseCase {
    private final PermissionsProjection permissionsProjection;
    private final PermissionsSource permissionsSource;

    public ApplyBucketGrantUseCase(
            PermissionsProjection permissionsProjection,
            PermissionsSource permissionsSource
    ) {
        this.permissionsProjection = permissionsProjection;
        this.permissionsSource = permissionsSource;
    }

    public void execute(PermissionsProjection.Event event) {
        if (permissionsProjection.apply(event)) {
            return;
        }
        var snapshot = permissionsSource.load(event.bucketId());
        if (snapshot == null || !event.bucketId().equals(snapshot.bucketId())
                || snapshot.revision() < event.revision()) {
            throw new IllegalStateException("Incomplete permissions snapshot");
        }
        permissionsProjection.replace(snapshot);
    }
}
