package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.IdentityDirectory;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class RegisterApplicationUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final IdentityDirectory identityDirectory;

    public RegisterApplicationUseCase(
        EnrollmentCatalog enrollmentCatalog,
        IdentityDirectory identityDirectory
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.identityDirectory = identityDirectory;
    }

    public IdentityDirectory.Issued execute(
        UUID actor,
        UUID registrationId,
        String name
    ) {
        enrollmentCatalog.requireAccountAdmin(actor);
        return identityDirectory.register(
                new IdentityDirectory.Registration(
                    registrationId,
                    name,
                    "APPLICATION",
                    "geo-storage"
                ));
    }
}
