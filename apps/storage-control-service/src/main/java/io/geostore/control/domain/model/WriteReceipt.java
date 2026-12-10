package io.geostore.control.domain.model;

import java.util.UUID;

public record WriteReceipt(
        UUID operationId,
        UUID revisionId,
        String status,
        UUID actualRevision,
        UUID expectedRevision,
        UUID representationId
) {}
