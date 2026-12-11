package io.geostore.control.application.usecase.recovery;

import io.geostore.control.application.boundary.identityadmin.RegionTaskChannels;
import io.geostore.control.application.boundary.recovery.RegionRecoveryAuthority;

import org.springframework.stereotype.Service;

@Service
public class CreateRegionalSnapshotUseCase {
    private final RegionTaskChannels regionTaskChannels;
    private final RegionRecoveryAuthority regionRecoveryAuthority;

    public CreateRegionalSnapshotUseCase(
        RegionTaskChannels regionTaskChannels,
        RegionRecoveryAuthority regionRecoveryAuthority
    ) {
        this.regionTaskChannels = regionTaskChannels;
        this.regionRecoveryAuthority = regionRecoveryAuthority;
    }

    public RegionRecoveryAuthority.Snapshot execute(String region) {
        regionTaskChannels.ensure(region);
        return regionRecoveryAuthority.snapshot(region);
    }
}
