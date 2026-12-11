package io.geostore.control.application.usecase.lifecycle;

import io.geostore.control.application.boundary.Lifecycle;
import io.geostore.control.domain.model.WriteReceipt;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class RevokeBucketGrantUseCase {
    private final Lifecycle lifecycle;

    public RevokeBucketGrantUseCase(Lifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    public WriteReceipt execute(
        UUID owner,
        UUID bucket,
        UUID subject,
        String role,
        UUID request
    ) {
        return lifecycle.revoke(
            owner,
            bucket,
            subject,
            role,
            request
        );
    }
}
