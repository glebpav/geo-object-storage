package io.geostore.identity.application.boundary;

import io.geostore.identity.domain.ClientAccount;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ClientRegistry {
    record Registration(UUID registrationId, String displayName, String kind, String audience) {}

    void lock(UUID operation);

    Optional<ClientAccount> registered(UUID registrationId);

    boolean exists(UUID clientId);

    void register(
        UUID clientId,
        UUID subjectId,
        Registration registration
    );

    UUID addCredential(
        UUID clientId,
        String hash
    );

    boolean issueCredential(
        UUID clientId,
        UUID id,
        String hash
    );

    boolean disableCredential(
        UUID clientId,
        UUID credentialId
    );

    List<ClientAccount> accounts();
}
