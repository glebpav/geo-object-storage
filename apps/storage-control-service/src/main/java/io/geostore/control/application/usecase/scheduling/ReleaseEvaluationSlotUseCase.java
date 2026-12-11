package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.EvaluationSlots;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReleaseEvaluationSlotUseCase {
    private final EvaluationSlots evaluationSlots;

    public ReleaseEvaluationSlotUseCase(EvaluationSlots evaluationSlots) {
        this.evaluationSlots = evaluationSlots;
    }

    public void execute(UUID claimId) {
        evaluationSlots.release(claimId);
    }
}
