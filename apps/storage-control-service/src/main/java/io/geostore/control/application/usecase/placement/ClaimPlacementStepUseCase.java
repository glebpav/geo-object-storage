package io.geostore.control.application.usecase.placement;

import io.geostore.control.application.boundary.Placement;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ClaimPlacementStepUseCase {
    private final Placement placement;

    public ClaimPlacementStepUseCase(Placement placement) {
        this.placement = placement;
    }

    public Placement.Attempt execute(
        Placement.Worker worker,
        UUID stepId
    ) {
        return placement.claim(
            worker,
            stepId
        );
    }
}
