package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.PolicySettings;
import io.geostore.control.application.boundary.EvaluationRequests;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class RequestEvaluationUseCase {
    private final PolicySettings policySettings;
    private final EvaluationRequests evaluationRequests;

    public RequestEvaluationUseCase(
        PolicySettings policySettings,
        EvaluationRequests evaluationRequests
    ) {
        this.policySettings = policySettings;
        this.evaluationRequests = evaluationRequests;
    }

    @Transactional
    public Optional<EvaluationRequests.Page> execute(
        UUID actor,
        EvaluationRequests.Manual manual
    ) {
        policySettings.requireAdministrator(actor);
        int count =
                (manual.revisionId() == null ? 0 : 1)
                        + (manual.classId() == null ? 0 : 1)
                        + (manual.revisionIds() == null ? 0 : 1);
        if (manual.requestId() == null
                || count != 1
                || (manual.revisionIds() != null
                        && (manual.revisionIds().isEmpty()
                                || manual.revisionIds().size() > 1000
                                || manual.revisionIds().stream()
                                        .anyMatch(java.util.Objects::isNull)))) {
            throw new EvaluationRequests.InvalidScope();
        }
        var scope =
                manual.revisionId() != null
                        ? Map.of(
                            "revisionId",
                            manual.revisionId()
                        )
                        : manual.classId() != null
                                ? Map.of(
                                    "classId",
                                    manual.classId()
                                )
                                : Map.of(
                                    "revisionIds",
                                    manual.revisionIds().stream().distinct().sorted().toList()
                                );
        evaluationRequests.submit(
            actor,
            manual.requestId(),
            scope
        );
        return evaluationRequests.find(
            actor,
            manual.requestId(),
            null
        );
    }
}
