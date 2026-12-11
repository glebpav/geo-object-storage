package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ArchiveStorageClassUseCase {
    private final ConsoleConfiguration consoleConfiguration;

    public ArchiveStorageClassUseCase(ConsoleConfiguration consoleConfiguration) {
        this.consoleConfiguration = consoleConfiguration;
    }

    public void execute(
        UUID actor,
        UUID id,
        long expectedVersion
    ) {
        consoleConfiguration.archiveClass(
            actor,
            id,
            expectedVersion
        );
    }
}
