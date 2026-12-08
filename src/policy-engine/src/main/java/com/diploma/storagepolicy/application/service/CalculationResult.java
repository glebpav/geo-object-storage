package com.diploma.storagepolicy.application.service;

import com.diploma.storagepolicy.domain.model.PolicyRule;
import com.diploma.storagepolicy.domain.validation.ValidationError;

import java.util.List;

public record CalculationResult(
        String status,
        CalculationSummary summary,
        List<RecommendedStateResult> recommendedStates,
        List<PolicyRule> rules,
        CalculationMetrics metrics,
        List<BaselineComparisonResult> baselineComparison,
        List<ValidationError> validationWarnings
) {

    public CalculationResult {
        recommendedStates = recommendedStates == null ? List.of() : List.copyOf(recommendedStates);
        rules = rules == null ? List.of() : List.copyOf(rules);
        baselineComparison = baselineComparison == null ? List.of() : List.copyOf(baselineComparison);
        validationWarnings = validationWarnings == null ? List.of() : List.copyOf(validationWarnings);
    }
}
