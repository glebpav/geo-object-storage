package io.geostore.region.application.usecase.upload;

import io.geostore.region.application.boundary.ObjectStore;
import io.geostore.region.application.boundary.UploadJournal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class CleanAbandonedUploadsUseCase {
    private static final Logger log = LoggerFactory.getLogger(CleanAbandonedUploadsUseCase.class);
    private final UploadJournal uploadJournal;
    private final ObjectStore objectStore;

    public CleanAbandonedUploadsUseCase(
        UploadJournal uploadJournal,
        ObjectStore objectStore
    ) {
        this.uploadJournal = uploadJournal;
        this.objectStore = objectStore;
    }

    public void execute() {
        for (String key : uploadJournal.claimAbandoned()) {
            try {
                objectStore.remove(key);
                uploadJournal.removedAbandoned(key);
            } catch (RuntimeException error) {
                log.warn(
                    "Abandoned physical attempt will be retried ({})",
                    error.getClass().getSimpleName()
                );
            }
        }
    }
}
