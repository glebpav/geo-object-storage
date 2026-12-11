package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.EvaluationSlots;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ClaimEvaluationSlotUseCase {
    private final EvaluationSlots evaluationSlots;

    public ClaimEvaluationSlotUseCase(EvaluationSlots evaluationSlots) {
        this.evaluationSlots = evaluationSlots;
    }

    public void execute(
        UUID claimId,
        UUID jobId
    ) {
        evaluationSlots.claim(
            claimId,
            jobId
        );
    }
}
