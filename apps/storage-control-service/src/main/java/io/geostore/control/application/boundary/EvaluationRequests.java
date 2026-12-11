package io.geostore.control.application.boundary;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EvaluationRequests {
    record Outcome(UUID revisionId, String status, UUID jobId) {}
    record Page(UUID requestId, String status, List<Outcome> items, UUID nextAfter) {}

    Optional<Page> find(
        UUID actor,
        UUID requestId,
        UUID after
    );
}
