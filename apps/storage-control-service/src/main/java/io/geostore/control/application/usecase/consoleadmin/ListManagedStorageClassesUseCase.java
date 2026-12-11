package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;
import java.util.UUID;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ListManagedStorageClassesUseCase {
    private final ConsoleConfiguration consoleConfiguration;

    public ListManagedStorageClassesUseCase(ConsoleConfiguration consoleConfiguration) {
        this.consoleConfiguration = consoleConfiguration;
    }

    public List<ConsoleConfiguration.ClassSpec> execute(UUID actor) {
        return consoleConfiguration.classes(actor);
    }
}
