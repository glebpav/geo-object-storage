package io.geostore.control.application.boundary;

import io.geostore.control.domain.model.WriteReceipt;

import java.util.UUID;

public interface Lifecycle {
    WriteReceipt delete(
        UUID owner,
        UUID bucket,
        String key,
        UUID request,
        UUID expected
    );

    WriteReceipt revoke(
        UUID owner,
        UUID bucket,
        UUID subject,
        String role,
        UUID request
    );

    WriteReceipt mode(
        UUID owner,
        UUID bucket,
        String mode,
        UUID request
    );
}
