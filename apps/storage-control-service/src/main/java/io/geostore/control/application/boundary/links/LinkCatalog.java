package io.geostore.control.application.boundary.links;

import io.geostore.control.domain.model.links.DownloadGrant;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface LinkCatalog {
    record Candidate(String regionId, URI endpoint) {}
    record Current(UUID revisionId, long generation, List<Candidate> candidates) {}

    Current current(
            UUID bucketId,
            String key,
            UUID ownerId,
            boolean publicRead
    );
}
