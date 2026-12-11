package io.geostore.control.application.boundary;

import java.time.Instant;
import java.util.UUID;

public interface ReplicaLosses {
    record Evidence(
            UUID revisionId,
            String physicalKey,
            String condition,
            Instant firstObservedAt,
            Instant confirmedAt
    ) {}

    void accept(
            String region,
            UUID representationId,
            Evidence evidence
    );

    final class InvalidEvidence extends RuntimeException {}
    final class MismatchedRepresentation extends RuntimeException {}
}
