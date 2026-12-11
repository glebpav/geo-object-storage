package io.geostore.control.application.usecase.console;

import io.geostore.control.application.boundary.console.PlacementConsole;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReadOperatorOperationUseCase {
    private final PlacementConsole placementConsole;

    public ReadOperatorOperationUseCase(PlacementConsole placementConsole) {
        this.placementConsole = placementConsole;
    }

    public PlacementConsole.Operation execute(
        UUID actor,
        UUID id
    ) {
        return placementConsole.operation(
            actor,
            id
        );
    }
}
