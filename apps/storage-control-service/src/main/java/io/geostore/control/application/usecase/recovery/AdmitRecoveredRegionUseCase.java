package io.geostore.control.application.usecase.recovery;

import io.geostore.control.application.boundary.recovery.RegionRecoveryAuthority;

import org.springframework.stereotype.Service;

@Service
public class AdmitRecoveredRegionUseCase {
    private final RegionRecoveryAuthority regionRecoveryAuthority;

    public AdmitRecoveredRegionUseCase(RegionRecoveryAuthority regionRecoveryAuthority) {
        this.regionRecoveryAuthority = regionRecoveryAuthority;
    }

    public RegionRecoveryAuthority.Admission execute(
        String region,
        RegionRecoveryAuthority.Proof proof
    ) {
        return regionRecoveryAuthority.admit(
            region,
            proof
        );
    }
}
