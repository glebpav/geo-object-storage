package io.geostore.region.application.usecase.read;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.boundary.ReadAuthority;
import io.geostore.region.application.boundary.ReadCatalog;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class GetObjectUseCase {
    private final AccessRules accessRules;
    private final ReadAuthority readAuthority;
    private final ReadCatalog readCatalog;

    public GetObjectUseCase(
        AccessRules accessRules,
        ReadAuthority readAuthority,
        ReadCatalog readCatalog
    ) {
        this.accessRules = accessRules;
        this.readAuthority = readAuthority;
        this.readCatalog = readCatalog;
    }

    public ReadCatalog.Admission execute(
        UUID bucketId,
        String key,
        UUID subjectId,
        boolean refresh,
        UUID expectedRevision,
        UUID expectedRepresentation,
        String expectedChecksum
    ) {
        accessRules.require(
            bucketId,
            subjectId,
            AccessRules.Action.READ
        );
        if (refresh || !readCatalog.hasEntry(
            bucketId,
            key
        )) {
            readCatalog.refresh(readAuthority.resolve(
                bucketId,
                key
            ));
        }
        return readCatalog.admit(
            bucketId,
            key,
            subjectId,
            expectedRevision,
            expectedRepresentation,
            expectedChecksum
        );
    }
}
