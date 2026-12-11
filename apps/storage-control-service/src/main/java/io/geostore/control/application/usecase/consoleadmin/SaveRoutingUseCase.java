package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class SaveRoutingUseCase {
    private final ConsoleConfiguration consoleConfiguration;

    public SaveRoutingUseCase(ConsoleConfiguration consoleConfiguration) {
        this.consoleConfiguration = consoleConfiguration;
    }

    public ConsoleConfiguration.Routing execute(
        UUID actor,
        ConsoleConfiguration.Routing routing
    ) {
        return consoleConfiguration.saveRouting(
            actor,
            routing
        );
    }
}
