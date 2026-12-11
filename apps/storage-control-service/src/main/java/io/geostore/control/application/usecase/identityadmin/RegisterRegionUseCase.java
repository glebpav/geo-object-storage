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
        validate(region);
        enrollmentCatalog.addRegion(region);
        regionTaskChannels.ensure(region.regionId());
    }

    static void validate(EnrollmentCatalog.Request request) {
        var endpoint = request.endpoint();
        if (request.regionId() == null
                || !request.regionId().matches("[A-Za-z][A-Za-z0-9-]{0,47}")
                || endpoint == null
                || !"https".equals(endpoint.getScheme())
                || endpoint.getHost() == null
                || endpoint.getUserInfo() != null
                || endpoint.getFragment() != null
                || endpoint.getQuery() != null
                || !endpoint.getPath().isEmpty() && !endpoint.getPath().equals("/")) {
            throw new IllegalArgumentException("Invalid region, instance or public HTTPS endpoint");
        }
        var capacity = request.capacity();
        if (capacity != null
                && (capacity.freeBytes() <= 0
                        || !Double.isFinite(capacity.storageCostPerGb())
                        || capacity.storageCostPerGb() < 0
                        || !Double.isFinite(capacity.availability())
                        || capacity.availability() <= 0
                        || capacity.availability() > 1
                        || !Double.isFinite(capacity.cpuCostUnit())
                        || capacity.cpuCostUnit() < 0)) {
            throw new IllegalArgumentException("Invalid initial model inputs");
        }
    }
}
