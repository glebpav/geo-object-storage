package com.diploma.storagepolicy.domain.model;

import java.util.List;

public record Scenario(
        ScenarioMeta meta,
        List<Region> regions,
        List<NetworkLink> networkLinks,
        List<ObjectClassProfile> objectClasses,
        List<CompressionProfile> compressionProfiles,
        ModelParameters modelParameters,
        List<BaselineType> baselines
) {

    public Scenario {
        regions = regions == null ? List.of() : List.copyOf(regions);
        networkLinks = networkLinks == null ? List.of() : List.copyOf(networkLinks);
        objectClasses = objectClasses == null ? List.of() : List.copyOf(objectClasses);
        compressionProfiles = compressionProfiles == null ? List.of() : List.copyOf(compressionProfiles);
        modelParameters = modelParameters == null ? ModelParameters.defaults() : modelParameters;
        baselines = baselines == null ? List.of() : List.copyOf(baselines);
    }
}
