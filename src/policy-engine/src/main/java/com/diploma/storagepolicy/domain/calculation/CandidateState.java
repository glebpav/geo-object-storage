package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.ObjectState;

public record CandidateState(
        CandidateOperation operation,
        ObjectState state,
        String targetRegion,
        String targetCompressionProfile
) {
}
