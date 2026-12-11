package io.geostore.region.adapter.control;

import io.geostore.region.application.boundary.ClosedSourceReads;
import io.geostore.region.application.boundary.PlacementCoordinator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SourceReleaseRecovery {
    private final ClosedSourceReads closedSourceReads;
    private final PlacementCoordinator placementCoordinator;

    public SourceReleaseRecovery(
            ClosedSourceReads closedSourceReads,
            PlacementCoordinator placementCoordinator
    ) {
        this.closedSourceReads = closedSourceReads;
        this.placementCoordinator = placementCoordinator;
    }

    @Scheduled(fixedDelayString = "${storage.source-release-retry-ms:5000}")
    public void deliverPending() {
        for (var attempt : closedSourceReads.pending()) {
            placementCoordinator.releaseSource(attempt);
            closedSourceReads.delivered(attempt);
        }
    }
}
