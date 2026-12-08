package com.diploma.storagepolicy.domain.model;

import java.util.List;

public record ObjectClassProfile(
        String name,
        DataType dataType,
        double sizeGb,
        double compressibility,
        int minReplicas,
        int maxReplicas,
        double writeRate,
        double latencySlaMs,
        double availabilityRequirement,
        List<LoadProfile> loadProfiles
) {

    public ObjectClassProfile {
        loadProfiles = loadProfiles == null ? List.of() : List.copyOf(loadProfiles);
    }
}
