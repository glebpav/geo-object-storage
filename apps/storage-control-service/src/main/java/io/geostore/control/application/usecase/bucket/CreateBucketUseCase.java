package io.geostore.control.application.usecase.bucket;

import io.geostore.control.application.boundary.BucketCatalog;
import io.geostore.control.domain.model.Bucket;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class CreateBucketUseCase {
    private final BucketCatalog bucketCatalog;

    public CreateBucketUseCase(BucketCatalog bucketCatalog) {
        this.bucketCatalog = bucketCatalog;
    }

    public Bucket execute(
            UUID actor,
            UUID requestId,
            String name
    ) {
        if (name == null || !name.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")) {
            throw new IllegalArgumentException("Invalid bucket name");
        }
        return bucketCatalog.create(
                actor,
                requestId,
                name
        );
    }
}
