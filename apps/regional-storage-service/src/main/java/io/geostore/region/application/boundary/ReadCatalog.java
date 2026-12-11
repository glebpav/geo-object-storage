package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.CatalogRecord;
import java.util.UUID;

public interface ReadCatalog {
    void apply(CatalogRecord record);

    void refresh(CatalogRecord record);

    boolean hasEntry(
            UUID bucketId,
            String key
    );

    Admission admit(
            UUID bucketId,
            String key,
            UUID subjectId,
            UUID expectedRevision,
            UUID expectedRepresentation,
            String expectedChecksum
    );

    void release(UUID readId);

    record Admission(
            CatalogRecord record,
            CatalogRecord.Replica replica,
            UUID readId
    ) {}
}
