package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.*;

import org.springframework.stereotype.Service;

import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class ChangeRegionalCredentialUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final IdentityDirectory identityDirectory;

    public ChangeRegionalCredentialUseCase(
        EnrollmentCatalog enrollmentCatalog,
        IdentityDirectory identityDirectory
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.identityDirectory = identityDirectory;
    }

    public IdentityDirectory.Issued execute(
        UUID actor,
        String region,
        UUID clientId,
        UUID credentialId,
        boolean replace
    ) {
        enrollmentCatalog.requireRegionAdmin(actor);
        if (!enrollmentCatalog.hasInstance(
            region,
            clientId
        )) throw new NoSuchElementException();
        if (replace) return identityDirectory.replace(
            clientId,
            credentialId
        );
        identityDirectory.disable(
            clientId,
            credentialId
        );
        return null;
    }
}
