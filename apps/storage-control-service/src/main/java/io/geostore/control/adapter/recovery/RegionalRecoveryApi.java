package io.geostore.control.adapter.recovery;

import io.geostore.control.adapter.web.RegionIdentity;
import io.geostore.control.application.boundary.recovery.RegionRecoveryAuthority;
import io.geostore.control.application.usecase.recovery.AdmitRecoveredRegionUseCase;
import io.geostore.control.application.usecase.recovery.CreateRegionalSnapshotUseCase;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/recovery")
public class RegionalRecoveryApi {
    private final RegionIdentity regionIdentity;
    private final CreateRegionalSnapshotUseCase createRegionalSnapshotUseCase;
    private final AdmitRecoveredRegionUseCase admitRecoveredRegionUseCase;

    public RegionalRecoveryApi(
        RegionIdentity regionIdentity,
        CreateRegionalSnapshotUseCase createRegionalSnapshotUseCase,
        AdmitRecoveredRegionUseCase admitRecoveredRegionUseCase
    ) {
        this.regionIdentity = regionIdentity;
        this.createRegionalSnapshotUseCase = createRegionalSnapshotUseCase;
        this.admitRecoveredRegionUseCase = admitRecoveredRegionUseCase;
    }

    @PostMapping("/snapshot")
    public RegionRecoveryAuthority.Snapshot snapshot(@AuthenticationPrincipal Jwt jwt) {
        return createRegionalSnapshotUseCase.execute(regionIdentity.region(jwt));
    }

    @PostMapping("/admission")
    public RegionRecoveryAuthority.Admission admit(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody RegionRecoveryAuthority.Proof proof
    ) {
        return admitRecoveredRegionUseCase.execute(
            regionIdentity.region(jwt),
            proof
        );
    }
}
