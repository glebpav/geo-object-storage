package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class GetRoutingConfigurationUseCase {
    private final ConsoleConfiguration consoleConfiguration;

    public GetRoutingConfigurationUseCase(ConsoleConfiguration consoleConfiguration) {
        this.consoleConfiguration = consoleConfiguration;
    }

    public ConsoleConfiguration.Routing execute(UUID actor) {
        return consoleConfiguration.routing(actor);
    }
}
