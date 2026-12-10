package com.diploma.storagepolicy.application.service;

import com.diploma.storagepolicy.domain.model.ObjectState;

public record RecommendedStateResult(
        String objectClassName,
        ObjectState currentState,
        ObjectState recommendedState
) {
}
