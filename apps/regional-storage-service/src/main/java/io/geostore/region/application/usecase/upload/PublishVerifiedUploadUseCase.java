package io.geostore.region.application.usecase.upload;

import io.geostore.region.application.boundary.ObjectStore;
import io.geostore.region.application.boundary.ReplicaPublisher;
import io.geostore.region.application.boundary.UploadJournal;
import io.geostore.region.domain.model.VerifiedUpload;
import io.geostore.region.domain.model.WriteResult;

import org.springframework.stereotype.Service;

@Service
public class PublishVerifiedUploadUseCase {
    private final ReplicaPublisher replicaPublisher;
    private final UploadJournal uploadJournal;
    private final ObjectStore objectStore;

    public PublishVerifiedUploadUseCase(
        ReplicaPublisher replicaPublisher,
        UploadJournal uploadJournal,
        ObjectStore objectStore
    ) {
        this.replicaPublisher = replicaPublisher;
        this.uploadJournal = uploadJournal;
        this.objectStore = objectStore;
    }

    public WriteResult execute(VerifiedUpload verifiedUpload) {
        WriteResult result = replicaPublisher.publish(verifiedUpload);
        if ("PENDING".equals(result.status()) && result.representationId() == null) {
            return result;
        }
        boolean conflict = "CONFLICT".equals(result.status());
        boolean otherAttempt =
                result.representationId() != null
                        && !verifiedUpload.representationId().equals(result.representationId());
        if (conflict || otherAttempt) {
            objectStore.remove(verifiedUpload.physicalKey());
        }
        uploadJournal.finish(
            verifiedUpload.representationId(),
            !conflict && !otherAttempt
        );
        return result;
    }
}
