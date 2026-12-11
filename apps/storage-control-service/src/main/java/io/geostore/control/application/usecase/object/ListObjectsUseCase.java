package io.geostore.control.application.usecase.object;

import io.geostore.control.application.boundary.ObjectMetadata;

import org.springframework.stereotype.Service;

import java.util.UUID;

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
        return objectMetadata.list(
            bucketId,
            subjectId,
            prefix,
            cursor,
            limit
        );
    }
}
