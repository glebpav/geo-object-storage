package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.EvaluationDecisions;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

@Service
public class ApplyEvaluationDecisionUseCase {
    private final EvaluationDecisions evaluationDecisions;

    public ApplyEvaluationDecisionUseCase(EvaluationDecisions evaluationDecisions) {
        this.evaluationDecisions = evaluationDecisions;
    }

    public void execute(
        UUID signalId,
        JsonNode decision
    ) {
        evaluationDecisions.apply(
            signalId,
            decision
        );
    }
}
