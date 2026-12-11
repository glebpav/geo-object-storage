package com.diploma.storagepolicy.domain.model;

import java.util.List;
import java.util.Map;

public record ObjectState(
        List<String> placedRegions,
        Map<String, String> routeByRequestRegion,
        String compressionProfileCode,
        ConsistencyMode consistencyMode,
        CostBreakdown costBreakdown
) {

    public ObjectState {
        placedRegions = placedRegions == null ? List.of() : List.copyOf(placedRegions);
        routeByRequestRegion = routeByRequestRegion == null ? Map.of() : Map.copyOf(routeByRequestRegion);
        consistencyMode = consistencyMode == null ? ConsistencyMode.ASYNC : consistencyMode;
    }

    public ObjectState withoutCostBreakdown() {
        return new ObjectState(
            placedRegions,
            routeByRequestRegion,
            compressionProfileCode,
            consistencyMode,
            null
        );
    }
}
