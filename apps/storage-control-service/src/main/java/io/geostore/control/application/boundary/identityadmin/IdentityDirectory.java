package io.geostore.control.application.boundary.identityadmin;

import java.util.List;
import java.util.UUID;

public interface IdentityDirectory {
    record Account(
            UUID clientId,
            UUID subjectId,
            String displayName,
            String kind,
            String audience,
            List<Credential> credentials) {}

    record Credential(UUID credentialId, boolean disabled) {}

    record Registration(UUID registrationId, String displayName, String kind, String audience) {}

    record Issued(
            UUID clientId, UUID subjectId, UUID credentialId, String secret, boolean created) {
        @Override
        public String toString() {
            return "Issued[clientId=" + clientId + ", created=" + created + "]";
        }
    }

    List<Account> accounts();

    Issued register(Registration registration);

    Issued issue(
        UUID clientId,
        UUID requestId
    );

    Issued replace(
        UUID clientId,
        UUID credentialId
    );

    void disable(
        UUID clientId,
        UUID credentialId
    );
}
