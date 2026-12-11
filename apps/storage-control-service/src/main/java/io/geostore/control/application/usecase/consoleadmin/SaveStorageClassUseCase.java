package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class SaveStorageClassUseCase {
    private final ConsoleConfiguration consoleConfiguration;

    public SaveStorageClassUseCase(ConsoleConfiguration consoleConfiguration) {
        this.consoleConfiguration = consoleConfiguration;
    }

    public ConsoleConfiguration.ClassSpec execute(
        UUID actor,
        ConsoleConfiguration.ClassEdit edit
    ) {
        return consoleConfiguration.saveClass(
            actor,
            edit
        );
    }
}
