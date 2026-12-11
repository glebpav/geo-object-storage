package io.geostore.region.application.usecase.multipart;

import io.geostore.region.application.boundary.*;
import io.geostore.region.domain.model.*;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class OpenMultipartUseCase {
    private final AccessRules accessRules;
    private final MultipartSessions multipartSessions;
    private final MultipartStore multipartStore;

    public OpenMultipartUseCase(
        AccessRules accessRules,
        MultipartSessions multipartSessions,
        MultipartStore multipartStore
    ) {
        this.accessRules = accessRules;
        this.multipartSessions = multipartSessions;
        this.multipartStore = multipartStore;
    }

    public UUID execute(
        Upload upload,
        MultipartSession.Manifest manifest
    ) {
        accessRules.require(
            upload.bucketId(),
            upload.ownerId(),
            AccessRules.Action.WRITE
        );
        UUID id = multipartSessions.create(
            upload,
            manifest
        );
        return multipartSessions.locked(
            new MultipartSession.Key(
                upload.bucketId(),
                upload.ownerId(),
                id
            ),
            true,
            session -> {
                    if (session.state().equals("ACTIVE") && session.storeUploadId() == null) {
                        multipartSessions.attach(
                            session.id(),
                            multipartStore.open(session.physicalKey())
                        );
                    }
                    return session.id();
                }
        );
    }
}
