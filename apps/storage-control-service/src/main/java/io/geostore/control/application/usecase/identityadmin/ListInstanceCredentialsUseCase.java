package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.IdentityDirectory;
import java.util.List;
import java.util.UUID;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;

@Service
public class ListInstanceCredentialsUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final IdentityDirectory identityDirectory;

    public ListInstanceCredentialsUseCase(
            EnrollmentCatalog enrollmentCatalog,
            IdentityDirectory identityDirectory
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.identityDirectory = identityDirectory;
    }

    public List<IdentityDirectory.Credential> execute(
            UUID actor,
            String region,
            UUID clientId
    ) {
        enrollmentCatalog.requireRegionAdmin(actor);
        if (!enrollmentCatalog.hasInstance(
                region,
                clientId
        )) throw new NoSuchElementException();
        return identityDirectory.accounts().stream()
                .filter(account -> account.clientId().equals(clientId))
                .findFirst().orElseThrow().credentials();
    }
}
