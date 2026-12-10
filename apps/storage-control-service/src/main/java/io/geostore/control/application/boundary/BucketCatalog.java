package io.geostore.control.application.boundary;

import io.geostore.control.domain.model.Bucket;
import java.util.List;
import java.util.UUID;

public interface BucketCatalog {
    Bucket create(
            UUID actor,
            UUID requestId,
            String name
    );

    List<Bucket> list(UUID actor);
}
