package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.ObjectState;

public record EvaluationResult(
        ObjectState state,
        double currentCost,
        double candidateCost,
        double deltaCost,
        String targetRegion,
        String targetCompressionProfile,
        String reason
) {

    public double expectedGain() {
        return -deltaCost;
    }
}
