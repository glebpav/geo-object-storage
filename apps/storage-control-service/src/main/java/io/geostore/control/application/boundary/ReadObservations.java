package io.geostore.control.application.boundary;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ReadObservations {
    record Event(
            UUID revisionId,
            UUID subjectId,
            UUID readId,
            String kind,
            Instant observedAt,
            String originRegion
    ) {}

    record Batch(Instant since, Instant until, List<Event> events) {}

    void ingest(
            String region,
            Batch batch
    );
}
