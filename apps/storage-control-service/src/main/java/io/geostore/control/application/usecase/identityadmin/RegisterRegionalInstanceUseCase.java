package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.IdentityDirectory;
import io.geostore.control.application.boundary.identityadmin.RegionTaskChannels;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class RegisterRegionalInstanceUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final RegionTaskChannels regionTaskChannels;
    private final IdentityDirectory identityDirectory;

    public RegisterRegionalInstanceUseCase(
        EnrollmentCatalog enrollmentCatalog,
        RegionTaskChannels regionTaskChannels,
        IdentityDirectory identityDirectory
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.regionTaskChannels = regionTaskChannels;
        this.identityDirectory = identityDirectory;
    }

    public IdentityDirectory.Issued execute(
        UUID actor,
        EnrollmentCatalog.Request request
    ) {
        enrollmentCatalog.requireRegionAdmin(actor);
        RegisterRegionUseCase.validate(request);
        if (request.registrationId() == null
                || request.instanceName() == null
                || !request.instanceName().matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Invalid registration or instance name");
        }
        enrollmentCatalog.begin(request);
        regionTaskChannels.ensure(request.regionId());
        var registration =
                new IdentityDirectory.Registration(
                    request.registrationId(),
                    request.regionId() + "/" + request.instanceName(),
                    "INSTANCE",
                    "geo-internal"
                );
        var issued = identityDirectory.register(registration);
        enrollmentCatalog.bind(
            request.registrationId(),
            issued.subjectId(),
            issued.clientId()
        );
        return issued;
    }
}
