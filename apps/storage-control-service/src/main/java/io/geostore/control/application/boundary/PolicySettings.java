package io.geostore.control.application.boundary;

import tools.jackson.databind.JsonNode;

import java.util.UUID;

public interface PolicySettings {
    enum Section { SCHEDULER, MODEL }

    record Configuration(long version, JsonNode settings) {}
    record Change(long expectedVersion, JsonNode settings) {}

    void requireAdministrator(UUID actor);

    Configuration read(Section section);

    Configuration replace(
        UUID actor,
        Section section,
        Change change
    );

    final class Invalid extends RuntimeException {}
    final class Conflict extends RuntimeException {}
}
