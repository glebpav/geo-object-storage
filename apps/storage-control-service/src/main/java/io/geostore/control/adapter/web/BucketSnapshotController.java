package io.geostore.control.adapter.web;

import io.geostore.control.application.boundary.PermissionSnapshots.Snapshot;
import io.geostore.control.application.usecase.bucket.ReadPermissionSnapshotUseCase;
import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/buckets")
class BucketSnapshotController {
    private final RegionIdentity regionIdentity;
    private final ReadPermissionSnapshotUseCase readPermissionSnapshotUseCase;

    BucketSnapshotController(
            RegionIdentity regionIdentity,
            ReadPermissionSnapshotUseCase readPermissionSnapshotUseCase
    ) {
        this.regionIdentity = regionIdentity;
        this.readPermissionSnapshotUseCase = readPermissionSnapshotUseCase;
    }

    @GetMapping("/{bucketId}/permissions")
    Snapshot snapshot(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID bucketId
    ) {
        regionIdentity.region(jwt);
        return readPermissionSnapshotUseCase.execute(bucketId);
    }
}
