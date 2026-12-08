package com.diploma.storagepolicy.application.service;

public record CalculationMetrics(
        double totalCost,
        double totalStorageCost,
        double totalNetworkReadCost,
        double totalSyncCost,
        double totalCpuCost,
        double totalMigrationCost,
        double averageRiskAdjustedLatencyMs,
        double averageAvailability
) {
}
