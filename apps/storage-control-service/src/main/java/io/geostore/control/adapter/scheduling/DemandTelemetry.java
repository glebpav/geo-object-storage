package io.geostore.control.adapter.scheduling;

import io.geostore.control.adapter.web.RegionIdentity;
import io.geostore.control.application.boundary.ReadObservations;
import io.geostore.control.application.usecase.scheduling.IngestReadObservationsUseCase;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
class DemandTelemetry {
    private final RegionIdentity regionIdentity;
    private final IngestReadObservationsUseCase ingestReadObservationsUseCase;

    DemandTelemetry(
            RegionIdentity regionIdentity,
            IngestReadObservationsUseCase ingestReadObservationsUseCase
    ) {
        this.regionIdentity = regionIdentity;
        this.ingestReadObservationsUseCase = ingestReadObservationsUseCase;
    }

    @PostMapping("/internal/v1/demand/batches")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void ingest(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody ReadObservations.Batch batch
    ) {
        ingestReadObservationsUseCase.execute(
                regionIdentity.region(jwt),
                batch
        );
    }

    @ExceptionHandler(IngestReadObservationsUseCase.InvalidObservation.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalidObservation() {}
}
