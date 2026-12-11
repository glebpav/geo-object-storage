package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.RegionTaskChannels;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class RegisterRegionUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final RegionTaskChannels regionTaskChannels;

    public RegisterRegionUseCase(
        EnrollmentCatalog enrollmentCatalog,
        RegionTaskChannels regionTaskChannels
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.regionTaskChannels = regionTaskChannels;
    }

    public void execute(
        UUID actor,
        EnrollmentCatalog.Request region
    ) {
        enrollmentCatalog.requireRegionAdmin(actor);
        region.validateRegion();
        enrollmentCatalog.addRegion(region);
        regionTaskChannels.ensure(region.regionId());
    }
}
