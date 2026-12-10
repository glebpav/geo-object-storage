package io.geostore.control.application.boundary;

import io.geostore.control.domain.model.FirstCopy;
import io.geostore.control.domain.model.WriteReceipt;
import java.util.Optional;
import java.util.UUID;

public interface ObjectPublications {
    WriteReceipt register(
            String region,
            FirstCopy firstCopy
    );

    Optional<WriteReceipt> status(
            UUID ownerId,
            UUID operationId
    );
}
