package com.diploma.storagepolicy.domain.model;

public record LoadProfile(
        String regionCode,
        double readRate,
        Double currentReadRate,
        Double previousSmoothedReadRate
) {
}
