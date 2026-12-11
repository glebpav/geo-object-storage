package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.EvaluationDecisions;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ListEvaluationSignalsUseCase {
    private final EvaluationDecisions evaluationDecisions;

    public ListEvaluationSignalsUseCase(EvaluationDecisions evaluationDecisions) {
        this.evaluationDecisions = evaluationDecisions;
    }

    public List<EvaluationDecisions.Envelope> execute() {
        return evaluationDecisions.pending();
    }
}
