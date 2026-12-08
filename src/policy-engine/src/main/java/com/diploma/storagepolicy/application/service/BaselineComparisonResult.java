package com.diploma.storagepolicy.application.service;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.ObjectState;

public record BaselineComparisonResult(
        String objectClassName,
        BaselineType baselineType,
        ObjectState state,
        double totalCost,
        double deltaToRecommended
) {
}
