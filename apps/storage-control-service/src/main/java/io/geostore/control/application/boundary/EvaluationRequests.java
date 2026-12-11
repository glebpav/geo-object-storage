package io.geostore.control.application.boundary;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface EvaluationRequests {
    record Outcome(UUID revisionId, String status, UUID jobId) {}
    record Page(UUID requestId, String status, List<Outcome> items, UUID nextAfter) {}

    record Manual(UUID requestId, UUID revisionId, UUID classId, List<UUID> revisionIds) {}

    final class InvalidScope extends RuntimeException {}

    void submit(
        UUID actor,
        UUID requestId,
        Map<String, ?> scope
    );

    Optional<Page> find(
        UUID actor,
        UUID requestId,
        UUID after
    );
}
