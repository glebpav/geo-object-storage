package io.geostore.region.adapter.control;

import io.geostore.region.application.boundary.PlacementCoordinator;
import io.geostore.region.config.RegionalProcessRun;
import io.geostore.region.domain.model.PlacementAttempt;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

@Component
public class HttpPlacementCoordinator implements PlacementCoordinator {
    private final ControlClient controlClient;

    private final RegionalProcessRun regionalProcessRun;

    public HttpPlacementCoordinator(
        ControlClient controlClient,
        RegionalProcessRun regionalProcessRun
    ) {
        this.regionalProcessRun = regionalProcessRun;
        this.controlClient = controlClient;
    }

    @Override
    public PlacementAttempt claim(UUID stepId) {
        var response =
                controlClient
                        .api()
                        .post()
                        .uri(
                            "/internal/v1/steps/{id}/attempts",
                            stepId
                        )
                        .body(Map.of(
                            "processRunId",
                            regionalProcessRun.id()
                        ))
                        .retrieve()
                        .toEntity(PlacementAttempt.class);
        if (response.getStatusCode().value() == 202) {
            throw new IllegalStateException("Placement step is already in progress");
        }
        if (response.getBody() == null) {
            throw new IllegalStateException("No placement attempt");
        }
        return response.getBody();
    }

    @Override
    public void renew(PlacementAttempt attempt) {
        send(
            attempt,
            "renew",
            Map.of(
                "attemptNo",
                attempt.attemptNo()
            )
        );
    }

    @Override
    public void releaseSource(PlacementAttempt attempt) {
        send(
            attempt,
            "release-source",
            Map.of(
                "attemptNo",
                attempt.attemptNo()
            )
        );
    }

    @Override
    public void complete(
        PlacementAttempt attempt,
        long encodedLength,
        String encodedChecksum
    ) {
        try {
            send(
                attempt,
                "result",
                Map.of(
                    "attemptNo",
                    attempt.attemptNo(),
                    "representationId",
                    attempt.representationId(),
                    "physicalKey",
                    attempt.physicalKey(),
                    "encodedLength",
                    encodedLength,
                    "encodedChecksum",
                    encodedChecksum,
                    "profile",
                    attempt.targetProfile() == null ? "NONE" : attempt.targetProfile(),
                    "checksum",
                    attempt.checksum() == null ? "" : attempt.checksum(),
                    "sourceReadFinished",
                    true,
                    "success",
                    true
                )
            );
        } catch (org.springframework.web.client.HttpClientErrorException.Conflict fenced) {
            throw new io.geostore.region.domain.model.PlacementFenced();
        }
    }

    private void send(
        PlacementAttempt attempt,
        String operation,
        Object body
    ) {
        controlClient
                .api()
                .post()
                .uri(
                    "/internal/v1/steps/{id}/{operation}",
                    attempt.stepId(),
                    operation
                )
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }
}
