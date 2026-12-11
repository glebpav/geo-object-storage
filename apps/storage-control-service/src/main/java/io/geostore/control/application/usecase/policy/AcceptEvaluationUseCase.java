package io.geostore.control.application.usecase.policy;

import io.geostore.control.application.boundary.Evaluations;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class AcceptEvaluationUseCase {
    private final Evaluations evaluations;

    public AcceptEvaluationUseCase(Evaluations evaluations) {
        this.evaluations = evaluations;
    }

    public void execute(UUID jobId, Evaluations.Result result) {
        evaluations.accept(jobId,result);
    }
}
