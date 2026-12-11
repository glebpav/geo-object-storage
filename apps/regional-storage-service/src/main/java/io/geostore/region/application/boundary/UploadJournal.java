package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.Upload;
import io.geostore.region.domain.model.VerifiedUpload;
import java.util.List;
import java.util.UUID;

public interface UploadJournal {
    void begin(
            UUID representationId,
            String physicalKey,
            Upload upload
    );

    void verify(VerifiedUpload verifiedUpload);

    void finish(
            UUID representationId,
            boolean accepted
    );

    List<VerifiedUpload> awaitingRegistration();

    List<String> claimAbandoned();

    void removedAbandoned(String physicalKey);
}
