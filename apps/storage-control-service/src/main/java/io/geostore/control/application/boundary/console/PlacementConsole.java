package io.geostore.control.application.boundary.console;

import java.util.List;
import java.util.UUID;

public interface PlacementConsole {
    record StorageClass(
            UUID id,
            String name,
            long version,
            int minReplicas,
            int maxReplicas,
            String allowedRegions) {}

    record Replica(String regionId, String profile) {}

    record Job(
            UUID jobId,
            String reason,
            String status,
            long configVersion,
            String demandSource,
            UUID operationId) {}

    record Placement(
            UUID revisionId,
            UUID classId,
            int minReplicas,
            boolean canAssign,
            List<Replica> replicas,
            List<String> targetRegions,
            List<Job> jobs) {}

    record Step(UUID id, String regionId, String status, String kind) {}

    record Operation(
            UUID id,
            String status,
            String initiator,
            String reason,
            List<Step> steps,
            List<String> awaitingRegions) {}

    List<StorageClass> listClasses(UUID actor);

    Placement read(
        UUID actor,
        UUID bucket,
        String key
    );

    void assign(
        UUID actor,
        UUID bucket,
        String key,
        UUID expectedRevision,
        UUID classId
    );

    Operation operation(
        UUID actor,
        UUID id
    );

    class Missing extends RuntimeException {}

    class Conflict extends RuntimeException {}
}
