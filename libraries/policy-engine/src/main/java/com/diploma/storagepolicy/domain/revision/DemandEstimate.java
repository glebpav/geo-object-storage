package com.diploma.storagepolicy.domain.revision;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

public record DemandEstimate(
        Source source,
        Map<String, Double> readsPerHour
) {
    public enum Source {
        OBSERVED, CLASS_HISTORY, CONFIGURED, UNKNOWN
    }

    public DemandEstimate {
        readsPerHour = Map.copyOf(readsPerHour);
    }

    public static DemandEstimate from(RevisionPolicyInput input) {
        if (input.observedReadsPerHour() != null) {
            return new DemandEstimate(
                Source.OBSERVED,
                input.observedReadsPerHour()
            );
        }
        Map<String, Long> reads = new HashMap<>();
        Map<String, Double> hours = new HashMap<>();
        for (var row : input.classHistory()) {
            reads.merge(
                row.region(),
                row.reads(),
                Math::addExact
            );
            hours.merge(
                row.region(),
                row.observedObjectHours(),
                Double::sum
            );
        }
        Map<String, Double> rates = new TreeMap<>();
        for (var region : input.regions()) {
            double coverage = hours.getOrDefault(
                region.code(),
                0d
            );
            if (coverage > 0 && coverage >= input.minHistoryObjectHours()) {
                rates.put(
                    region.code(),
                    reads.get(region.code()) / coverage
                );
            }
        }
        if (!rates.isEmpty() && rates.size() == input.regions().size()) {
            return new DemandEstimate(
                Source.CLASS_HISTORY,
                rates
            );
        }
        if (input.configuredReadsPerHour() != null) {
            return new DemandEstimate(
                Source.CONFIGURED,
                input.configuredReadsPerHour()
            );
        }
        return new DemandEstimate(
            Source.UNKNOWN,
            Map.of()
        );
    }
}
