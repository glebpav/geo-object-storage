package io.geostore.control.application.boundary;

import java.util.UUID;

public interface EvaluationSlots {
    void claim(
        UUID claimId,
        UUID jobId
    );

    void release(UUID claimId);

    final class Occupied extends RuntimeException {}
}
