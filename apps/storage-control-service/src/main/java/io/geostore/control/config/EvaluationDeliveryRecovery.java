package io.geostore.control.config;

import io.geostore.control.application.boundary.UndeliveredEvaluations;
import io.geostore.control.application.usecase.recovery.RecoverEvaluationDeliveriesUseCase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public final class EvaluationDeliveryRecovery {
    private final RecoverEvaluationDeliveriesUseCase recoverEvaluationDeliveriesUseCase;
    private final Duration quietPeriod;

    public EvaluationDeliveryRecovery(
            UndeliveredEvaluations undeliveredEvaluations,
            @Value("${evaluation.delivery-quiet-period:PT5M}") Duration quietPeriod
    ) {
        this.recoverEvaluationDeliveriesUseCase = new RecoverEvaluationDeliveriesUseCase(undeliveredEvaluations);
        this.quietPeriod = quietPeriod;
    }

    @Scheduled(fixedDelayString = "${evaluation.delivery-check-ms:30000}")
    public void recover() {
        recoverEvaluationDeliveriesUseCase.execute(quietPeriod);
    }
}
