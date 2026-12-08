package com.diploma.storagepolicy.domain.model;

public record ModelParameters(
        double latencyWeight,
        double storageWeight,
        double networkWeight,
        double syncWeight,
        double cpuWeight,
        double migrationWeight,
        double availabilityWeight,
        double budgetWeight,
        double riskCoefficient,
        double smoothingFactor,
        double addReplicaThreshold,
        double deleteReplicaThreshold,
        double compressionChangeThreshold,
        double minimumCompressionRatio,
        double latencyBeta,
        double storageBeta,
        double networkBeta,
        double syncBeta,
        double cpuBeta,
        double migrationBeta,
        boolean robustLatencyEnabled,
        boolean useAvailabilityPenalty,
        boolean useBudgetPenalty,
        Double budgetLimit,
        double hotK,
        double hotThreshold
) {

    public static ModelParameters defaults() {
        return new ModelParameters(
                0.3,
                0.25,
                0.2,
                0.1,
                0.05,
                0.1,
                1.0,
                1.0,
                1.0,
                0.7,
                0.05,
                0.1,
                0.05,
                1.2,
                100.0,
                10.0,
                10.0,
                10.0,
                10.0,
                10.0,
                true,
                true,
                false,
                null,
                0.05,
                100.0
        );
    }
}
