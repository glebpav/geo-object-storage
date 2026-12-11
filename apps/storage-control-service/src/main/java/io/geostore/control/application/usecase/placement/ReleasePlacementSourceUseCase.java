package io.geostore.control.application.usecase.placement;

import io.geostore.control.application.boundary.Placement;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReleasePlacementSourceUseCase {
    private final Placement placement;

    public ReleasePlacementSourceUseCase(Placement placement) {
        this.placement = placement;
    }

    public void execute(
        Placement.Worker worker,
        UUID stepId,
        long attempt
    ) {
        placement.release(
            worker,
            stepId,
            attempt
        );
    }
}
