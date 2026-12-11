package io.geostore.control.adapter.web;

import io.geostore.control.application.boundary.Placement;
import io.geostore.control.application.usecase.placement.ClaimPlacementStepUseCase;
import io.geostore.control.application.usecase.placement.CompletePlacementStepUseCase;
import io.geostore.control.application.usecase.placement.ReleasePlacementSourceUseCase;
import io.geostore.control.application.usecase.placement.RenewPlacementLeaseUseCase;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/steps/{id}")
class PlacementAttemptController {
    private final RegionIdentity regionIdentity;
    private final ClaimPlacementStepUseCase claimPlacementStepUseCase;
    private final RenewPlacementLeaseUseCase renewPlacementLeaseUseCase;
    private final ReleasePlacementSourceUseCase releasePlacementSourceUseCase;
    private final CompletePlacementStepUseCase completePlacementStepUseCase;

    private record Number(long attemptNo) {}

    private record Claim(UUID processRunId) {}

    PlacementAttemptController(
        RegionIdentity regionIdentity,
        ClaimPlacementStepUseCase claimPlacementStepUseCase,
        RenewPlacementLeaseUseCase renewPlacementLeaseUseCase,
        ReleasePlacementSourceUseCase releasePlacementSourceUseCase,
        CompletePlacementStepUseCase completePlacementStepUseCase
    ) {
        this.regionIdentity = regionIdentity;
        this.claimPlacementStepUseCase = claimPlacementStepUseCase;
        this.renewPlacementLeaseUseCase = renewPlacementLeaseUseCase;
        this.releasePlacementSourceUseCase = releasePlacementSourceUseCase;
        this.completePlacementStepUseCase = completePlacementStepUseCase;
    }

    private Placement.Worker worker(
        Jwt jwt,
        UUID runId
    ) {
        return new Placement.Worker(
            regionIdentity.region(jwt),
            UUID.fromString(jwt.getSubject()),
            runId
        );
    }

    @PostMapping("/attempts")
    ResponseEntity<Placement.Attempt> claim(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody Claim claim
    ) {
        if (claim.processRunId() == null) {
            return ResponseEntity.badRequest().build();
        }
        var attempt = claimPlacementStepUseCase.execute(
            worker(
                jwt,
                claim.processRunId()
            ),
            id
        );
        return attempt == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(attempt);
    }

    @PostMapping("/renew")
    void renew(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody Number lease
    ) {
        renewPlacementLeaseUseCase.execute(
            worker(
                jwt,
                null
            ),
            id,
            lease.attemptNo()
        );
    }

    @PostMapping("/release-source")
    void release(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody Number lease
    ) {
        releasePlacementSourceUseCase.execute(
            worker(
                jwt,
                null
            ),
            id,
            lease.attemptNo()
        );
    }

    @PostMapping("/result")
    void complete(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody Placement.Result result
    ) {
        completePlacementStepUseCase.execute(
            worker(
                jwt,
                null
            ),
            id,
            result
        );
    }
}
