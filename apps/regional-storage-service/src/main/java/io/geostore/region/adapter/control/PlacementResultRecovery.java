package io.geostore.region.adapter.control;

import io.geostore.region.application.boundary.*;
import io.geostore.region.domain.model.PlacementFenced;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PlacementResultRecovery {
    private static final Logger log = LoggerFactory.getLogger(PlacementResultRecovery.class);
    private final PlacementResults placementResults;
    private final PlacementJournal placementJournal;
    private final PlacementCoordinator placementCoordinator;
    private final ObjectStore objectStore;

    public PlacementResultRecovery(
            PlacementResults placementResults,
            PlacementJournal placementJournal,
            PlacementCoordinator placementCoordinator,
            ObjectStore objectStore
    ) {
        this.placementResults = placementResults;
        this.placementJournal = placementJournal;
        this.placementCoordinator = placementCoordinator;
        this.objectStore = objectStore;
    }

    @Scheduled(fixedDelayString = "${storage.placement-results-retry-ms:5000}")
    public void resume() {
        for (var candidate : placementResults.pending()) {
            try {
                placementJournal.verified(
                    candidate.attempt(),
                    candidate.size(),
                    candidate.checksum()
                );
                placementCoordinator.complete(
                    candidate.attempt(),
                    candidate.size(),
                    candidate.checksum()
                );
                placementResults.clear(candidate.attempt());
            } catch (PlacementFenced rejected) {
                placementResults.abandon(candidate.attempt());
            } catch (RuntimeException error) {
                log.warn(
                    "Result for placement {} remains pending ({})",
                    candidate.attempt().stepId(),
                    error.getClass().getSimpleName()
                );
            }
        }
        for (String key : placementResults.abandoned()) {
            objectStore.remove(key);
            placementResults.swept(key);
        }
    }
}
