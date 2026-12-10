package io.geostore.region.application.boundary;

import java.util.UUID;

public interface AccessRules {
    void require(
            UUID bucketId,
            UUID subjectId,
            Action action
    );

    enum Action { READ, WRITE }
}
