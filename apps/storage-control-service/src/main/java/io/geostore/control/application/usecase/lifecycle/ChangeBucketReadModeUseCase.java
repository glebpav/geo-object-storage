package io.geostore.control.application.usecase.lifecycle;

import io.geostore.control.application.boundary.Lifecycle;
import io.geostore.control.domain.model.WriteReceipt;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ChangeBucketReadModeUseCase {
    private final Lifecycle lifecycle;

    public ChangeBucketReadModeUseCase(Lifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    public WriteReceipt execute(
        UUID owner,
        UUID bucket,
        String mode,
        UUID request
    ) {
        return lifecycle.mode(
            owner,
            bucket,
            mode,
            request
        );
    }
}
