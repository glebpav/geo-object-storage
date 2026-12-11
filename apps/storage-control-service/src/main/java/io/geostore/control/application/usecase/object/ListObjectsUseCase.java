package io.geostore.control.application.usecase.object;

import io.geostore.control.application.boundary.ObjectMetadata;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ListObjectsUseCase {
    private final ObjectMetadata objectMetadata;

    public ListObjectsUseCase(ObjectMetadata objectMetadata) {
        this.objectMetadata = objectMetadata;
    }

    public ObjectMetadata.Page execute(
            UUID bucketId,
            UUID subjectId,
            String prefix,
            String cursor,
            int limit
    ) {
        return objectMetadata.list(bucketId, subjectId, prefix, cursor, limit);
    }
}
