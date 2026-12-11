package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleAccess;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class GetConsoleAccessUseCase {
    private final ConsoleAccess consoleAccess;

    public GetConsoleAccessUseCase(ConsoleAccess consoleAccess) {
        this.consoleAccess = consoleAccess;
    }

    public ConsoleAccess.Actions execute(
        UUID subject,
        UUID bucketId
    ) {
        return consoleAccess.forSubject(
            subject,
            bucketId
        );
    }
}
