package io.geostore.control.application.usecase.placement;

import io.geostore.control.application.boundary.Placement;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class CompletePlacementStepUseCase {
    private final Placement placement;

    public CompletePlacementStepUseCase(Placement placement) {
        this.placement = placement;
    }

    public void execute(
        Placement.Worker worker,
        UUID stepId,
        Placement.Result result
    ) {
        placement.complete(
            worker,
            stepId,
            result
        );
    }
}
