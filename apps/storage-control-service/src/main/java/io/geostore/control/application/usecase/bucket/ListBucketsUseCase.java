package io.geostore.control.application.usecase.bucket;

import io.geostore.control.application.boundary.BucketCatalog;
import io.geostore.control.domain.model.Bucket;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ListBucketsUseCase {
    private final BucketCatalog bucketCatalog;

    public ListBucketsUseCase(BucketCatalog bucketCatalog) {
        this.bucketCatalog = bucketCatalog;
    }

    public List<Bucket> execute(UUID actor) {
        return bucketCatalog.list(actor);
    }
}
