package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.PlacementAttempt;

public interface PlacementJournal {
    void verified(
            PlacementAttempt attempt,
            long encodedLength,
            String encodedChecksum
    );

    boolean closeAndCheckUnused(PlacementAttempt attempt);

    void removed(PlacementAttempt attempt);
}
