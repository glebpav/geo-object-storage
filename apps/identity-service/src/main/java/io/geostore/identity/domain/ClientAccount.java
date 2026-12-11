package io.geostore.identity.domain;

import java.util.List;
import java.util.UUID;

public record ClientAccount(
        UUID clientId,
        UUID subjectId,
        String displayName,
        String kind,
        String audience,
        List<Credential> credentials) {
    public record Credential(UUID credentialId, boolean disabled) {}

    public record Issued(
            UUID clientId, UUID subjectId, UUID credentialId, String secret, boolean created) {
        @Override
        public String toString() {
            return "Issued[clientId=" + clientId + ", created=" + created + "]";
        }
    }
}
