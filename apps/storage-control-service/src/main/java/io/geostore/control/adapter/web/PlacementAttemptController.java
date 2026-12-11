package io.geostore.control.adapter.web;

import io.geostore.control.application.boundary.Placement;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/steps/{id}")
class PlacementAttemptController {
    private final RegionIdentity regionIdentity;
    private final Placement placement;
    private record Number(long attemptNo) {}
    private record Claim(UUID processRunId) {}

    PlacementAttemptController(RegionIdentity regionIdentity, Placement placement) {
        this.regionIdentity = regionIdentity;
        this.placement = placement;
    }

    private Placement.Worker worker(Jwt jwt, UUID runId) {
        return new Placement.Worker(regionIdentity.region(jwt),UUID.fromString(jwt.getSubject()), runId);
    }

    @PostMapping("/attempts")
    ResponseEntity<Placement.Attempt> claim(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody Claim claim) {
        if (claim.processRunId() == null) {
            return ResponseEntity.badRequest().build();
        }
        var attempt = placement.claim(worker(jwt, claim.processRunId()),id);
        return attempt == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(attempt);
    }

    @PostMapping("/renew")
    void renew(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,@RequestBody Number lease) {
        placement.renew(worker(jwt, null),id,lease.attemptNo());
    }

    @PostMapping("/release-source")
    void release(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Number lease) {
        placement.release(worker(jwt, null),id,lease.attemptNo());
    }

    @PostMapping("/result")
    void complete(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@RequestBody Placement.Result result) {
        placement.complete(worker(jwt, null),id,result);
    }
}
