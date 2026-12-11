package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.ReplicaLosses;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@Service
public class ReportReplicaLossUseCase {
    private final ReplicaLosses replicaLosses;

    public ReportReplicaLossUseCase(ReplicaLosses replicaLosses) {
        this.replicaLosses = replicaLosses;
    }

    public void execute(
        String region,
        UUID representationId,
        ReplicaLosses.Evidence evidence
    ) {
        if (evidence.revisionId() == null
                || evidence.physicalKey() == null
                || evidence.condition() == null
                || !Set.of(
                    "MISSING_KEY",
                    "LENGTH_MISMATCH",
                    "CHECKSUM_MISMATCH"
                )
                        .contains(evidence.condition())
                || evidence.confirmedAt() == null
                || evidence.firstObservedAt() == null
                || evidence.confirmedAt().isBefore(evidence.firstObservedAt().plusSeconds(10))
                || evidence.confirmedAt().isAfter(Instant.now().plusSeconds(30))) {
            throw new ReplicaLosses.InvalidEvidence();
        }
        replicaLosses.accept(
            region,
            representationId,
            evidence
        );
    }
}
