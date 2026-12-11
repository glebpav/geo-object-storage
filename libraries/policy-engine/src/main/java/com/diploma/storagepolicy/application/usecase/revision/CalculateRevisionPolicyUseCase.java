package com.diploma.storagepolicy.application.usecase.revision;

import com.diploma.storagepolicy.domain.revision.DemandEstimate;
import com.diploma.storagepolicy.domain.revision.RevisionPlacementSearch;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyInput;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyResult;

public final class CalculateRevisionPolicyUseCase {
    public RevisionPolicyResult execute(RevisionPolicyInput revisionPolicyInput) {
        DemandEstimate demandEstimate = DemandEstimate.from(revisionPolicyInput);
        return new RevisionPlacementSearch(
            revisionPolicyInput,
            demandEstimate
        ).calculate();
    }
}
