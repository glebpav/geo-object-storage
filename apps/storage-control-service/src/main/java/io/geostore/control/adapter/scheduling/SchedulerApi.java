package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.EvaluationRequests;
import io.geostore.control.application.boundary.PolicySettings;
import io.geostore.control.application.usecase.scheduling.ChangePolicySettingsUseCase;
import io.geostore.control.application.usecase.scheduling.GetEvaluationRequestUseCase;
import io.geostore.control.application.usecase.scheduling.GetPolicySettingsUseCase;
import io.geostore.control.application.usecase.scheduling.RequestEvaluationUseCase;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
class SchedulerApi {
    private final GetPolicySettingsUseCase getPolicySettingsUseCase;
    private final ChangePolicySettingsUseCase changePolicySettingsUseCase;
    private final RequestEvaluationUseCase requestEvaluationUseCase;
    private final GetEvaluationRequestUseCase getEvaluationRequestUseCase;

    SchedulerApi(
        GetPolicySettingsUseCase getPolicySettingsUseCase,
        ChangePolicySettingsUseCase changePolicySettingsUseCase,
        RequestEvaluationUseCase requestEvaluationUseCase,
        GetEvaluationRequestUseCase getEvaluationRequestUseCase
    ) {
        this.getPolicySettingsUseCase = getPolicySettingsUseCase;
        this.changePolicySettingsUseCase = changePolicySettingsUseCase;
        this.requestEvaluationUseCase = requestEvaluationUseCase;
        this.getEvaluationRequestUseCase = getEvaluationRequestUseCase;
    }

    @GetMapping("/v1/policy/scheduler")
    PolicySettings.Configuration scheduler(@AuthenticationPrincipal Jwt jwt) {
        return getPolicySettingsUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            PolicySettings.Section.SCHEDULER
        );
    }

    @PutMapping("/v1/policy/scheduler")
    PolicySettings.Configuration scheduler(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody PolicySettings.Change change
    ) {
        return changePolicySettingsUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            PolicySettings.Section.SCHEDULER,
            change
        );
    }

    @GetMapping("/v1/policy/model")
    PolicySettings.Configuration model(@AuthenticationPrincipal Jwt jwt) {
        return getPolicySettingsUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            PolicySettings.Section.MODEL
        );
    }

    @PutMapping("/v1/policy/model")
    PolicySettings.Configuration model(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody PolicySettings.Change change
    ) {
        return changePolicySettingsUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            PolicySettings.Section.MODEL,
            change
        );
    }

    @PostMapping("/v1/evaluation-requests")
    EvaluationRequests.Page manual(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody EvaluationRequests.Manual manual
    ) {
        return requestEvaluationUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            manual
        ).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/v1/evaluation-requests/{id}")
    EvaluationRequests.Page scan(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestParam(required = false) UUID after
    ) {
        return getEvaluationRequestUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            id,
            after
        ).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @ExceptionHandler({PolicySettings.Invalid.class, EvaluationRequests.InvalidScope.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalidRequest() {}

    @ExceptionHandler(PolicySettings.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void configurationConflict() {}
}
