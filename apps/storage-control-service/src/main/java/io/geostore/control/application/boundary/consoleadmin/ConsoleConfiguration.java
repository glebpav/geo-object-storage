package io.geostore.control.application.boundary.consoleadmin;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ConsoleConfiguration {
    record Routing(
            long version,
            String fallbackRegion,
            long freshnessMs,
            long minProbePauseMs,
            int probeBytes,
            long probeBudgetBytes,
            long budgetWindowMs) {}

    record ClassSpec(
            UUID id,
            String name,
            long version,
            int minReplicas,
            int maxReplicas,
            List<String> allowedRegions,
            Map<String, Double> demandProfile) {}

    record ClassEdit(
            UUID id,
            Long expectedVersion,
            String name,
            int minReplicas,
            int maxReplicas,
            List<String> allowedRegions,
            Map<String, Double> demandProfile) {}

    Routing currentRouting();

    Routing routing(UUID actor);

    Routing saveRouting(
        UUID actor,
        Routing routing
    );

    List<ClassSpec> classes(UUID actor);

    ClassSpec saveClass(
        UUID actor,
        ClassEdit edit
    );

    void archiveClass(
        UUID actor,
        UUID id,
        long expectedVersion
    );

    class Conflict extends RuntimeException {}

    class Missing extends RuntimeException {}
}
