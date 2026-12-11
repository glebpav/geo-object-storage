package io.geostore.control.application.usecase.policy;

import io.geostore.control.application.boundary.Evaluations;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class LoadEvaluationUseCase {
    private final Evaluations evaluations;

    public LoadEvaluationUseCase(Evaluations evaluations) {
        this.evaluations = evaluations;
    }

    public Evaluations.Snapshot execute(UUID jobId) {
        return evaluations.snapshot(jobId);
    }
}
