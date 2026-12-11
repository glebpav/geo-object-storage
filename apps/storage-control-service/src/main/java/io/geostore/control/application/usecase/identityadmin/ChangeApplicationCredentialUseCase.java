package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.IdentityDirectory;

import org.springframework.stereotype.Service;

import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class ChangeApplicationCredentialUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final IdentityDirectory identityDirectory;

    public ChangeApplicationCredentialUseCase(
        EnrollmentCatalog enrollmentCatalog,
        IdentityDirectory identityDirectory
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.identityDirectory = identityDirectory;
    }

    public IdentityDirectory.Issued execute(
        UUID actor,
        UUID clientId,
        UUID credentialId,
        boolean replace
    ) {
        enrollmentCatalog.requireAccountAdmin(actor);
        boolean application =
                identityDirectory.accounts().stream()
                        .anyMatch(
                                a ->
                                        a.clientId().equals(clientId)
                                                && "APPLICATION".equals(a.kind()));
        if (!application) throw new NoSuchElementException();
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
