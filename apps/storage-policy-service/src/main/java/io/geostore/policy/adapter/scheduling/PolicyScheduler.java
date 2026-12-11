package io.geostore.policy.adapter.scheduling;

import io.geostore.policy.adapter.control.PolicyAccessToken;
import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase;
import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase.Settings;
import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase.Signal;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

public class PolicyScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(PolicyScheduler.class);
    private final AssessEvaluationTriggerUseCase assessEvaluationTriggerUseCase;
    private final PolicyAccessToken policyAccessToken;
    private final RestClient controlClient;
    private final ScheduledExecutorService renewals =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("policy-budget-renewal").factory());

    public PolicyScheduler(
        AssessEvaluationTriggerUseCase assessEvaluationTriggerUseCase,
        PolicyAccessToken policyAccessToken,
        RestClient controlClient
    ) {
        this.assessEvaluationTriggerUseCase = assessEvaluationTriggerUseCase;
        this.policyAccessToken = policyAccessToken;
        this.controlClient = controlClient;
    }

    private record Envelope(UUID signalId, Settings settings, Signal signal) {}

    @Scheduled(fixedDelayString = "${policy.scheduler-ms:3000}")
    public void poll() {
        try {
            var pending =
                    authorized(
                            token ->
                                    controlClient
                                            .get()
                                            .uri("/internal/v1/evaluation-signals")
                                            .headers(h -> h.setBearerAuth(token))
                                            .retrieve()
                                            .body(
                                                    new ParameterizedTypeReference<
                                                            List<Envelope>>() {}));
            if (pending == null) return;
            for (var event : pending) {
                var decision = assessEvaluationTriggerUseCase.execute(
                    event.settings,
                    event.signal
                );
                authorized(
                        token ->
                                controlClient
                                        .post()
                                        .uri(
                                            "/internal/v1/evaluation-signals/{id}/decision",
                                            event.signalId
                                        )
                                        .headers(h -> h.setBearerAuth(token))
                                        .body(decision)
                                        .retrieve()
                                        .toBodilessEntity());
            }
        } catch (RuntimeException failure) {
            LOG.warn(
                "Evaluation signals awaiting retry ({})",
                failure.getClass().getSimpleName()
            );
        }
    }

    public void runWithSlot(
        UUID jobId,
        Runnable evaluate
    ) {
        UUID claimId = UUID.randomUUID();
        claim(
            claimId,
            jobId
        );
        Thread worker = Thread.currentThread();
        var renewal =
                renewals.scheduleWithFixedDelay(
                    () -> {
                            try {
                                claim(
                                    claimId,
                                    jobId
                                );
                            } catch (RuntimeException lost) {
                                worker.interrupt();
                                throw lost;
                            }
                        },
                    30,
                    30,
                    TimeUnit.SECONDS
                );
        try {
            evaluate.run();
        } finally {
            renewal.cancel(false);
            try {
                authorized(
                        token ->
                                controlClient
                                        .delete()
                                        .uri(
                                            "/internal/v1/evaluation-slots/{id}",
                                            claimId
                                        )
                                        .headers(h -> h.setBearerAuth(token))
                                        .retrieve()
                                        .toBodilessEntity());
            } catch (RuntimeException failure) {
                LOG.warn(
                    "Evaluation slot will expire ({})",
                    failure.getClass().getSimpleName()
                );
            }
        }
    }

    private void claim(
        UUID id,
        UUID job
    ) {
        authorized(
                token ->
                        controlClient
                                .put()
                                .uri(
                                    "/internal/v1/evaluation-slots/{id}?jobId={job}",
                                    id,
                                    job
                                )
                                .headers(h -> h.setBearerAuth(token))
                                .retrieve()
                                .toBodilessEntity());
    }

    private <T> T authorized(Function<String, T> request) {
        String token = policyAccessToken.current();
        try {
            return request.apply(token);
        } catch (HttpClientErrorException.Unauthorized e) {
            policyAccessToken.invalidate(token);
            return request.apply(policyAccessToken.current());
        }
    }

    @PreDestroy
    void shutdown() {
        renewals.shutdownNow();
    }
}
