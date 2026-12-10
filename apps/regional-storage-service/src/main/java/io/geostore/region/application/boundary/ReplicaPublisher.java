package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.VerifiedUpload;
import io.geostore.region.domain.model.WriteResult;

public interface ReplicaPublisher {
    WriteResult publish(VerifiedUpload verifiedUpload);
}
