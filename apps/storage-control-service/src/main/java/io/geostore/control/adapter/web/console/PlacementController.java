package io.geostore.control.adapter.web.console;

import io.geostore.control.application.boundary.console.PlacementConsole;
import io.geostore.control.application.usecase.console.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
class PlacementController {
    record Items<T>(List<T> items) {}

    record Assignment(UUID expectedRevision, UUID classId) {}

    private final ListStorageClassesUseCase listStorageClassesUseCase;
    private final ReadPlacementUseCase readPlacementUseCase;
    private final AssignStorageClassUseCase assignStorageClassUseCase;
    private final ReadOperatorOperationUseCase readOperatorOperationUseCase;

    PlacementController(
        ListStorageClassesUseCase listStorageClassesUseCase,
        ReadPlacementUseCase readPlacementUseCase,
        AssignStorageClassUseCase assignStorageClassUseCase,
        ReadOperatorOperationUseCase readOperatorOperationUseCase
    ) {
        this.listStorageClassesUseCase = listStorageClassesUseCase;
        this.readPlacementUseCase = readPlacementUseCase;
        this.assignStorageClassUseCase = assignStorageClassUseCase;
        this.readOperatorOperationUseCase = readOperatorOperationUseCase;
    }

    @GetMapping("/v1/storage-classes")
    Items<PlacementConsole.StorageClass> classes(@AuthenticationPrincipal Jwt jwt) {
        return new Items<>(listStorageClassesUseCase.execute(UUID.fromString(jwt.getSubject())));
    }

    @GetMapping("/v1/buckets/{bucket}/placement")
    PlacementConsole.Placement placement(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucket,
        @RequestParam String key
    ) {
        return readPlacementUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            bucket,
            key
        );
    }

    @PutMapping("/v1/buckets/{bucket}/storage-class")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void assign(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucket,
        @RequestParam String key,
        @RequestBody Assignment assignment
    ) {
        assignStorageClassUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            bucket,
            key,
            assignment.expectedRevision(),
            assignment.classId()
        );
    }

    @GetMapping("/v1/admin/operations/{id}")
    PlacementConsole.Operation operation(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id
    ) {
        return readOperatorOperationUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            id
        );
    }

    @ExceptionHandler(PlacementConsole.Missing.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void missing() {}

    @ExceptionHandler(PlacementConsole.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void conflict() {}

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalid() {}
}
