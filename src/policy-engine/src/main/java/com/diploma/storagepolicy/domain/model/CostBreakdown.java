package com.diploma.storagepolicy.domain.model;

public record CostBreakdown(
        double effectiveSizeGb,
        double meanLatencyMs,
        double latencyDeviationMs,
        double riskAdjustedLatencyMs,
        double availability,
        double storageCost,
        double networkReadCost,
        double syncCost,
        double cpuCost,
        double migrationCost,
        double slaPenalty,
        double availabilityPenalty,
        double budgetPenalty,
        double hotCompressionPenalty,
        double totalCost
) {
}
