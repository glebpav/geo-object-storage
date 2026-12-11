package io.geostore.control.adapter.web.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;
import io.geostore.control.application.usecase.consoleadmin.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/admin")
class ConsoleConfigurationController {
    private final GetRoutingConfigurationUseCase getRoutingConfigurationUseCase;
    private final ListManagedStorageClassesUseCase listManagedStorageClassesUseCase;
    private final SaveStorageClassUseCase saveStorageClassUseCase;
    private final ArchiveStorageClassUseCase archiveStorageClassUseCase;
    private final SaveRoutingUseCase saveRoutingUseCase;

    ConsoleConfigurationController(
        GetRoutingConfigurationUseCase getRoutingConfigurationUseCase,
        ListManagedStorageClassesUseCase listManagedStorageClassesUseCase,
        SaveStorageClassUseCase saveStorageClassUseCase,
        ArchiveStorageClassUseCase archiveStorageClassUseCase,
        SaveRoutingUseCase saveRoutingUseCase
    ) {
        this.getRoutingConfigurationUseCase = getRoutingConfigurationUseCase;
        this.listManagedStorageClassesUseCase = listManagedStorageClassesUseCase;
        this.saveStorageClassUseCase = saveStorageClassUseCase;
        this.archiveStorageClassUseCase = archiveStorageClassUseCase;
        this.saveRoutingUseCase = saveRoutingUseCase;
    }

    record Items<T>(List<T> items) {}

    @GetMapping("/routing")
    ConsoleConfiguration.Routing routing(@AuthenticationPrincipal Jwt jwt) {
        return getRoutingConfigurationUseCase.execute(UUID.fromString(jwt.getSubject()));
    }

    @PutMapping("/routing")
    ConsoleConfiguration.Routing saveRouting(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody ConsoleConfiguration.Routing routing
    ) {
        return saveRoutingUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            routing
        );
    }

    @GetMapping("/storage-classes")
    Items<ConsoleConfiguration.ClassSpec> classes(@AuthenticationPrincipal Jwt jwt) {
        return new Items<>(listManagedStorageClassesUseCase.execute(UUID.fromString(jwt.getSubject())));
    }

    @PostMapping("/storage-classes")
    @ResponseStatus(HttpStatus.CREATED)
    ConsoleConfiguration.ClassSpec create(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody ConsoleConfiguration.ClassEdit edit
    ) {
        if (edit.id() != null || edit.expectedVersion() != null)
            throw new IllegalArgumentException();
        return saveStorageClassUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            edit
        );
    }

    @PutMapping("/storage-classes/{id}")
    ConsoleConfiguration.ClassSpec update(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody ConsoleConfiguration.ClassEdit edit
    ) {
        if (!id.equals(edit.id())) throw new IllegalArgumentException();
        return saveStorageClassUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            edit
        );
    }

    @DeleteMapping("/storage-classes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void archive(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestParam long expectedVersion
    ) {
        archiveStorageClassUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            id,
            expectedVersion
        );
    }

    @ExceptionHandler(ConsoleConfiguration.Missing.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void missing() {}

    @ExceptionHandler(ConsoleConfiguration.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void conflict() {}

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalid() {}
}
