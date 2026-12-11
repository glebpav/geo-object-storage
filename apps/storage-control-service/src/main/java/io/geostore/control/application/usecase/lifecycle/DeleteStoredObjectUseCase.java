package io.geostore.control.application.usecase.lifecycle;

import io.geostore.control.application.boundary.Lifecycle;
import io.geostore.control.domain.model.WriteReceipt;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class DeleteStoredObjectUseCase {
    private final Lifecycle lifecycle;

    public DeleteStoredObjectUseCase(Lifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    public WriteReceipt execute(
        UUID owner,
        UUID bucket,
        String key,
        UUID request,
        UUID expected
    ) {
        return lifecycle.delete(
            owner,
            bucket,
            key,
            request,
            expected
        );
    }
}
