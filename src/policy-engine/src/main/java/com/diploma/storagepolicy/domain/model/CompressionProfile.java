package com.diploma.storagepolicy.domain.model;

public record CompressionProfile(
        String code,
        double ratio,
        double compressionCpuCost,
        double decompressionCpuCost,
        double decompressionLatencyMs,
        double complexity
) {
}
