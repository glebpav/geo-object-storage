package com.diploma.storagepolicy.domain.model;

public record Region(
        String code,
        String name,
        double capacityGb,
        double storageCostPerGb,
        double cpuCostUnit,
        double availability
) {
}
