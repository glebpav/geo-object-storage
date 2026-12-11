package io.geostore.control.application.usecase.recovery;

import io.geostore.control.application.boundary.UndeliveredEvaluations;

import java.time.Duration;

public final class RecoverEvaluationDeliveriesUseCase {
    private final UndeliveredEvaluations undeliveredEvaluations;

    public RecoverEvaluationDeliveriesUseCase(UndeliveredEvaluations undeliveredEvaluations) {
        this.undeliveredEvaluations = undeliveredEvaluations;
    }

    public void execute(Duration quietPeriod) {
        if (quietPeriod.isNegative() || quietPeriod.isZero()) {
            throw new IllegalArgumentException("Delivery quiet period must be positive");
        }
        undeliveredEvaluations.requeue(quietPeriod);
    }
}
