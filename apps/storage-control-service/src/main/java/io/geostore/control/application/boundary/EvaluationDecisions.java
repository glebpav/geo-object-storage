package io.geostore.control.application.boundary;

import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.UUID;

public interface EvaluationDecisions {
    record Envelope(UUID signalId, JsonNode settings, JsonNode signal) {}

    List<Envelope> pending();

    void apply(
        UUID signalId,
        JsonNode decision
    );
}
