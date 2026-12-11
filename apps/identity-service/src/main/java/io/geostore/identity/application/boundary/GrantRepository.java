package io.geostore.identity.application.boundary;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GrantRepository {
    record Client(UUID id, UUID subject, String audience, String redirectUri) {}

    record Code(UUID subject, UUID client, String audience, String redirectUri, String challenge) {}

    record Session(
            UUID id,
            UUID subject,
            UUID client,
            String audience,
            boolean consumed,
            boolean revoked) {}

    Optional<Client> findClient(UUID client);

    Optional<UUID> findUser(String login);

    List<String> activeSecrets(UUID client);

    void saveCode(
        String digest,
        Code code,
        Instant expiresAt
    );

    Optional<Code> consumeCode(String digest);

    void createSession(
        UUID session,
        UUID subject,
        UUID client,
        String audience,
        Instant expiresAt
    );

    void addRefresh(
        UUID session,
        String digest
    );

    Optional<Session> lockRefresh(String digest);

    void consumeRefresh(String digest);

    void revokeSession(UUID session);
}
