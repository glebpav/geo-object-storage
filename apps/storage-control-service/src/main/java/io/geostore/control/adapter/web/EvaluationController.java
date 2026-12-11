package io.geostore.control.adapter.web;

import io.geostore.control.application.boundary.Evaluations;
import io.geostore.control.application.usecase.policy.AcceptEvaluationUseCase;
import io.geostore.control.application.usecase.policy.LoadEvaluationUseCase;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/evaluations/{id}")
class EvaluationController {
    private final LoadEvaluationUseCase loadEvaluationUseCase;
    private final AcceptEvaluationUseCase acceptEvaluationUseCase;
    private final Set<String> policyClients;

    EvaluationController(
        LoadEvaluationUseCase loadEvaluationUseCase,
        AcceptEvaluationUseCase acceptEvaluationUseCase,
        @Value("${POLICY_CLIENT_IDS:00000000-0000-4000-8000-000000000103}")
                    Set<String> policyClients
    ) {
        this.loadEvaluationUseCase = loadEvaluationUseCase;
        this.acceptEvaluationUseCase = acceptEvaluationUseCase;
        this.policyClients = policyClients;
    }

    @GetMapping("/input")
    ResponseEntity<Evaluations.Snapshot> input(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id
    ) {
        requirePolicy(jwt);
        var snapshot = loadEvaluationUseCase.execute(id);
        return snapshot == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(snapshot);
    }

    @PostMapping("/result")
    void complete(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody Evaluations.Result result
    ) {
        requirePolicy(jwt);
        acceptEvaluationUseCase.execute(
            id,
            result
        );
    }

    private void requirePolicy(Jwt jwt) {
        if (!policyClients.contains(jwt.getClaimAsString("client_id"))) {
            throw new AccessDeniedException("Policy worker credentials required");
        }
    }
}
