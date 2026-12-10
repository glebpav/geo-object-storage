package io.geostore.region.domain.model;

import java.util.UUID;

public record WriteResult(
        UUID operationId,
        UUID revisionId,
        String status,
        UUID actualRevision,
        UUID expectedRevision,
        UUID representationId
) {}
