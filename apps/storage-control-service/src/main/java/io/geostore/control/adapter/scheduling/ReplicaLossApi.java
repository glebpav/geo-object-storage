package io.geostore.control.adapter.scheduling;

import io.geostore.control.adapter.web.RegionIdentity;
import io.geostore.control.application.boundary.ReplicaLosses;
import io.geostore.control.application.usecase.scheduling.ReportReplicaLossUseCase;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
class ReplicaLossApi {
    private final RegionIdentity regionIdentity;
    private final ReportReplicaLossUseCase reportReplicaLossUseCase;

    ReplicaLossApi(
        RegionIdentity regionIdentity,
        ReportReplicaLossUseCase reportReplicaLossUseCase
    ) {
        this.regionIdentity = regionIdentity;
        this.reportReplicaLossUseCase = reportReplicaLossUseCase;
    }

    @PutMapping("/internal/v1/representations/{id}/loss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody ReplicaLosses.Evidence evidence
    ) {
        reportReplicaLossUseCase.execute(
            regionIdentity.region(jwt),
            id,
            evidence
        );
    }

    @ExceptionHandler(ReplicaLosses.InvalidEvidence.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalidEvidence() {}

    @ExceptionHandler(ReplicaLosses.MismatchedRepresentation.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void mismatchedRepresentation() {}
}
