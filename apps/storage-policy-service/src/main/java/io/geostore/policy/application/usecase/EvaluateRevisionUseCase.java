package io.geostore.policy.application.usecase;

import com.diploma.storagepolicy.application.usecase.revision.CalculateRevisionPolicyUseCase;
import io.geostore.policy.application.boundary.EvaluationCatalog;

import java.util.UUID;

public final class EvaluateRevisionUseCase {
    private final EvaluationCatalog evaluationCatalog;
    private final CalculateRevisionPolicyUseCase calculateRevisionPolicyUseCase;

    public EvaluateRevisionUseCase(
        EvaluationCatalog evaluationCatalog,
        CalculateRevisionPolicyUseCase calculateRevisionPolicyUseCase
    ) {
        this.evaluationCatalog = evaluationCatalog;
        this.calculateRevisionPolicyUseCase = calculateRevisionPolicyUseCase;
    }

    public void execute(UUID jobId) {
        evaluationCatalog.load(jobId).ifPresent(snapshot -> {
            var result = calculateRevisionPolicyUseCase.execute(snapshot.input());
            evaluationCatalog.record(
                jobId,
                snapshot.snapshotId(),
                result
            );
        });
    }
}
