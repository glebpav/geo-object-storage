package com.diploma.storagepolicy.domain.model;

public record NetworkLink(
        String sourceRegion,
        String targetRegion,
        double latencyMs,
        double transferCostPerGb
) {
}
