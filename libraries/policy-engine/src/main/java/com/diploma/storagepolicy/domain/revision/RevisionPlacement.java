package com.diploma.storagepolicy.domain.revision;

import com.diploma.storagepolicy.domain.model.CompressionProfile;

record RevisionPlacement(
        RevisionPolicyInput.Region region,
        CompressionProfile profile,
        long encodedBytes,
        RevisionPolicyInput.Copy source,
        double transferCost
) {
    RevisionPolicyResult.Target target() {
        return new RevisionPolicyResult.Target(
            region.code(),
            profile.code(),
            source == null ? null : source.representationId()
        );
    }
}
