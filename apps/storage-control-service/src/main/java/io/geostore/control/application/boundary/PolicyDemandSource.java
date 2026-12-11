package io.geostore.control.application.boundary;

import java.util.Map;
import java.util.UUID;

public interface PolicyDemandSource {
    record Result(
            Map<String, Double> observedRates,
            Map<String, Long> historyReads,
            double objectHours,
            boolean complete) {}

    record ModelConfig(
            Map<String, Object> parameters,
            double minHistoryObjectHours,
            double latencySlaMs,
            double availabilityRequirement) {}

    default long configVersion() {
        return 1;
    }

    default ModelConfig modelConfig(long version) {
        return new ModelConfig(
            null,
            24,
            100,
            0.99
        );
    }

    Result facts(
        UUID jobId,
        UUID revisionId,
        UUID classId
    );
}
