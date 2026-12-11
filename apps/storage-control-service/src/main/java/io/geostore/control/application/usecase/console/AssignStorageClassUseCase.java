package io.geostore.control.application.usecase.console;

import io.geostore.control.application.boundary.console.PlacementConsole;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class AssignStorageClassUseCase {
    private final PlacementConsole placementConsole;

    public AssignStorageClassUseCase(PlacementConsole placementConsole) {
        this.placementConsole = placementConsole;
    }

    public void execute(
        UUID actor,
        UUID bucket,
        String key,
        UUID expectedRevision,
        UUID classId
    ) {
        placementConsole.assign(
            actor,
            bucket,
            key,
            expectedRevision,
            classId
        );
    }
}
