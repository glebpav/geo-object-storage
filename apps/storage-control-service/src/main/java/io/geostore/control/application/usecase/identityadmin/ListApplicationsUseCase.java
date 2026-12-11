package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.IdentityDirectory;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class ListApplicationsUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final IdentityDirectory identityDirectory;

    public ListApplicationsUseCase(
        EnrollmentCatalog enrollmentCatalog,
        IdentityDirectory identityDirectory
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.identityDirectory = identityDirectory;
    }

    public List<IdentityDirectory.Account> execute(UUID actor) {
        enrollmentCatalog.requireAccountAdmin(actor);
        return identityDirectory.accounts().stream()
                .filter(a -> "APPLICATION".equals(a.kind()))
                .toList();
    }
}
