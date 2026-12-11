package io.geostore.control.application.usecase.object;

import io.geostore.control.application.boundary.ObjectPublications;
import io.geostore.control.domain.model.WriteReceipt;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

@Service
public final class GetPublicationStatusUseCase {
    private final ObjectPublications objectPublications;

    public GetPublicationStatusUseCase(ObjectPublications objectPublications) {
        this.objectPublications = objectPublications;
    }

    public Optional<WriteReceipt> execute(
            UUID ownerId,
            UUID operationId
    ) {
        return objectPublications.status(
                ownerId,
                operationId
        );
    }
}
