package io.geostore.control.application.boundary;

import java.util.UUID;

public interface BucketGrants {
    long grant(
            UUID bucket,
            UUID actor,
            UUID subject,
            String role,
            UUID requestId
    );
}
