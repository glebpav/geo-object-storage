package io.geostore.control.application.usecase.placement;

import io.geostore.control.application.boundary.Placement;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class RenewPlacementLeaseUseCase {
    private final Placement placement;

    public RenewPlacementLeaseUseCase(Placement placement) {
        this.placement = placement;
    }

    public void execute(
        Placement.Worker worker,
        UUID stepId,
        long attempt
    ) {
        placement.renew(
            worker,
            stepId,
            attempt
        );
    }
}
