package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.PlacementAttempt;
import java.util.UUID;

public interface PlacementCoordinator {
    PlacementAttempt claim(UUID stepId);
    void renew(PlacementAttempt attempt);
    void releaseSource(PlacementAttempt attempt);
    void complete(
            PlacementAttempt attempt,
            long encodedLength,
            String encodedChecksum
    );
}
