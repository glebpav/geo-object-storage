package com.diploma.storagepolicy.domain.model;

public record PolicyRule(
        RuleAction action,
        String targetObjectClass,
        String targetRegion,
        String targetCompressionProfile,
        String condition,
        String reason,
        double expectedGain
) {
}
