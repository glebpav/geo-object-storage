package io.geostore.policy.application.boundary;

import com.diploma.storagepolicy.domain.revision.RevisionPolicyInput;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyResult;

import java.util.Optional;
import java.util.UUID;

public interface EvaluationCatalog {
    record Snapshot(
        UUID snapshotId,
        RevisionPolicyInput input
    ) {
        public Snapshot {
            java.util.Objects.requireNonNull(snapshotId);
            java.util.Objects.requireNonNull(input);
        }
    }

    Optional<Snapshot> load(UUID jobId);

    void record(
        UUID jobId,
        UUID snapshotId,
        RevisionPolicyResult result
    );
}
