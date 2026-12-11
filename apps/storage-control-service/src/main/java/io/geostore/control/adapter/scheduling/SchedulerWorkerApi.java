package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.EvaluationDecisions;
import io.geostore.control.application.boundary.EvaluationSlots;
import io.geostore.control.application.usecase.scheduling.ApplyEvaluationDecisionUseCase;
import io.geostore.control.application.usecase.scheduling.ClaimEvaluationSlotUseCase;
import io.geostore.control.application.usecase.scheduling.ListEvaluationSignalsUseCase;
import io.geostore.control.application.usecase.scheduling.ReleaseEvaluationSlotUseCase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
class SchedulerWorkerApi {
    private final ListEvaluationSignalsUseCase listEvaluationSignalsUseCase;
    private final ApplyEvaluationDecisionUseCase applyEvaluationDecisionUseCase;
    private final ClaimEvaluationSlotUseCase claimEvaluationSlotUseCase;
    private final ReleaseEvaluationSlotUseCase releaseEvaluationSlotUseCase;
    private final Set<String> policyClients;

    SchedulerWorkerApi(
        ListEvaluationSignalsUseCase listEvaluationSignalsUseCase,
        ApplyEvaluationDecisionUseCase applyEvaluationDecisionUseCase,
        ClaimEvaluationSlotUseCase claimEvaluationSlotUseCase,
        ReleaseEvaluationSlotUseCase releaseEvaluationSlotUseCase,
        @Value("${POLICY_CLIENT_IDS:00000000-0000-4000-8000-000000000103}") List<String> clients
    ) {
        this.listEvaluationSignalsUseCase = listEvaluationSignalsUseCase;
        this.applyEvaluationDecisionUseCase = applyEvaluationDecisionUseCase;
        this.claimEvaluationSlotUseCase = claimEvaluationSlotUseCase;
        this.releaseEvaluationSlotUseCase = releaseEvaluationSlotUseCase;
        this.policyClients = Set.copyOf(clients);
    }

    @GetMapping("/internal/v1/evaluation-signals")
    List<EvaluationDecisions.Envelope> pending(@AuthenticationPrincipal Jwt jwt) {
        service(jwt);
        return listEvaluationSignalsUseCase.execute();
    }

    @PostMapping("/internal/v1/evaluation-signals/{id}/decision")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decision(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody JsonNode decision
    ) {
        service(jwt);
        applyEvaluationDecisionUseCase.execute(
            id,
            decision
        );
    }

    @PutMapping("/internal/v1/evaluation-slots/{claimId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void claim(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID claimId,
        @RequestParam UUID jobId
    ) {
        service(jwt);
        claimEvaluationSlotUseCase.execute(
            claimId,
            jobId
        );
    }

    @DeleteMapping("/internal/v1/evaluation-slots/{claimId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID claimId
    ) {
        service(jwt);
        releaseEvaluationSlotUseCase.execute(claimId);
    }

    @ExceptionHandler(EvaluationSlots.Occupied.class)
    @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
    void occupied() {}

    private void service(Jwt jwt) {
        if (jwt.getClaimAsString("client_id") == null
                || !policyClients.contains(jwt.getClaimAsString("client_id")))
            throw new AccessDeniedException("Policy service required");
    }
}
