package io.geostore.control.application.usecase.console;

import io.geostore.control.application.boundary.console.PlacementConsole;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReadPlacementUseCase {
    private final PlacementConsole placementConsole;

    public ReadPlacementUseCase(PlacementConsole placementConsole) {
        this.placementConsole = placementConsole;
    }

    public PlacementConsole.Placement execute(
        UUID actor,
        UUID bucket,
        String key
    ) {
        return placementConsole.read(
            actor,
            bucket,
            key
        );
    }
}
