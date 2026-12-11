package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.CatalogRecord;
import java.util.UUID;

public interface ReadAuthority {
    CatalogRecord resolve(
            UUID bucketId,
            String key
    );

    void acknowledge(
            UUID barrierId,
            long revision
    );
}
