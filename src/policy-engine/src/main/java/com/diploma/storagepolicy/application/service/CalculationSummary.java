package com.diploma.storagepolicy.application.service;

public record CalculationSummary(
        int objectClassCount,
        int recommendedChangeCount,
        double totalRecommendedCost,
        double bestBaselineCost,
        double estimatedSavings
) {
}
