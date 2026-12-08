package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.ObjectState;

public record BaselineResult(
        BaselineType type,
        ObjectState state,
        double totalCost
) {
}
