package io.geostore.control.application.boundary;

import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.UUID;

public interface Evaluations {
    record Snapshot(UUID snapshotId, JsonNode input) {}

    record Target(String region, String profile, UUID sourceRepresentationId) {}

    record Result(
            UUID snapshotId,
            List<Target> targets,
            int remainingDeficit,
            String demandSource,
            Double cost,
            String reason) {}

    Snapshot snapshot(UUID jobId);

    void accept(
        UUID jobId,
        Result result
    );
}
