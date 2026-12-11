package io.geostore.control.application.usecase.console;

import io.geostore.control.application.boundary.console.PlacementConsole;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class ListStorageClassesUseCase {
    private final PlacementConsole placementConsole;

    public ListStorageClassesUseCase(PlacementConsole placementConsole) {
        this.placementConsole = placementConsole;
    }

    public List<PlacementConsole.StorageClass> execute(UUID actor) {
        return placementConsole.listClasses(actor);
    }
}
