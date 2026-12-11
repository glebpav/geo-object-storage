package com.diploma.storagepolicy.domain.revision;

import java.util.List;
import java.util.UUID;

public record RevisionPolicyResult(
        List<Target> targets,
        int remainingDeficit,
        DemandEstimate.Source demandSource,
        Double cost,
        String reason
) {
    public RevisionPolicyResult {
        targets = List.copyOf(targets);
    }

    public record Target(
            String region,
            String profile,
            UUID sourceRepresentationId
    ) {
    }
}
