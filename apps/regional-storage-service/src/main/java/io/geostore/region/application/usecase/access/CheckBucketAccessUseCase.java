package io.geostore.region.application.usecase.access;

import io.geostore.region.application.boundary.AccessRules;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public final class CheckBucketAccessUseCase {
    private final AccessRules accessRules;

    public CheckBucketAccessUseCase(AccessRules accessRules) {
        this.accessRules = accessRules;
    }

    public void execute(
            UUID bucketId,
            UUID subjectId,
            AccessRules.Action action
    ) {
        accessRules.require(
                bucketId,
                subjectId,
                action
        );
    }
}
