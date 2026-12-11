package io.geostore.control.application.usecase.lifecycle;

import io.geostore.control.application.boundary.BarrierAcknowledgements;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class AcknowledgeRegionalBarrierUseCase {
    private final BarrierAcknowledgements barrierAcknowledgements;

    public AcknowledgeRegionalBarrierUseCase(BarrierAcknowledgements barrierAcknowledgements) {
        this.barrierAcknowledgements = barrierAcknowledgements;
    }

    public void execute(
        UUID operation,
        String region,
        long revision
    ) {
        barrierAcknowledgements.acknowledge(
            operation,
            region,
            revision
        );
    }
}
