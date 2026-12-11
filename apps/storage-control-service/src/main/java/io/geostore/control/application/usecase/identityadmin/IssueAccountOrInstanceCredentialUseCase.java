package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.*;

import org.springframework.stereotype.Service;

import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class IssueAccountOrInstanceCredentialUseCase {
    private final EnrollmentCatalog enrollmentCatalog;
    private final IdentityDirectory identityDirectory;

    public IssueAccountOrInstanceCredentialUseCase(
        EnrollmentCatalog enrollmentCatalog,
        IdentityDirectory identityDirectory
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.identityDirectory = identityDirectory;
    }

    public IdentityDirectory.Issued execute(
        UUID actor,
        String region,
        UUID client,
        UUID requestId
    ) {
        if (requestId == null) throw new IllegalArgumentException("Request ID required");
        if (region == null) {
            enrollmentCatalog.requireAccountAdmin(actor);
            boolean allowed =
                    identityDirectory.accounts().stream()
                            .anyMatch(
                                    a ->
                                            a.clientId().equals(client)
                                                    && "APPLICATION".equals(a.kind()));
            if (!allowed) throw new NoSuchElementException();
        } else {
            enrollmentCatalog.requireRegionAdmin(actor);
            if (!enrollmentCatalog.hasInstance(
                region,
                client
            )) throw new NoSuchElementException();
        }
        return identityDirectory.issue(
            client,
            requestId
        );
    }
}
