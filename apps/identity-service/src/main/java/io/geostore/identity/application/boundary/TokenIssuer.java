package io.geostore.identity.application.boundary;

import java.util.UUID;

public interface TokenIssuer {
    record Access(String value, long expiresIn) {}

    Access issue(
        UUID subject,
        UUID client,
        String audience
    );
}
