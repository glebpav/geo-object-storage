package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.EvaluationRequests;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

@Service
public class GetEvaluationRequestUseCase {
    private final EvaluationRequests evaluationRequests;

    public GetEvaluationRequestUseCase(EvaluationRequests evaluationRequests) {
        this.evaluationRequests = evaluationRequests;
    }

    public Optional<EvaluationRequests.Page> execute(
        UUID actor,
        UUID requestId,
        UUID after
    ) {
        return evaluationRequests.find(
            actor,
            requestId,
            after
        );
    }
}
