package io.geostore.control.application.boundary.consoleadmin;

import io.geostore.control.application.boundary.console.PlacementConsole;

import java.util.List;
import java.util.UUID;

public interface OperationalHistory {
    record Entry(UUID id, String status, String reason) {}

    record Grant(UUID subjectId, String role) {}

    String mode(
        UUID actor,
        UUID bucket
    );

    List<Grant> grants(
        UUID actor,
        UUID bucket
    );

    List<Entry> search(
        UUID actor,
        UUID bucket,
        String key,
        String region
    );

    PlacementConsole.Operation catalogOperation(
        UUID actor,
        UUID operation
    );
}
