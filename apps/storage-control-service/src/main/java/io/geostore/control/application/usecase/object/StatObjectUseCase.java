package io.geostore.control.application.usecase.object;

import io.geostore.control.application.boundary.ObjectMetadata;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class StatObjectUseCase {
    private final ObjectMetadata objectMetadata;

    public StatObjectUseCase(ObjectMetadata objectMetadata) {
        this.objectMetadata = objectMetadata;
    }

    public ObjectMetadata.Metadata execute(
            UUID bucketId,
            UUID subjectId,
            String key
    ) {
        return objectMetadata.stat(bucketId, subjectId, key);
    }
}
