package io.geostore.control.adapter.web;


import io.geostore.control.application.usecase.lifecycle.AcknowledgeRegionalBarrierUseCase;
import io.geostore.control.application.usecase.lifecycle.ChangeBucketReadModeUseCase;
import io.geostore.control.application.usecase.lifecycle.DeleteStoredObjectUseCase;
import io.geostore.control.application.usecase.lifecycle.RevokeBucketGrantUseCase;
import io.geostore.control.domain.model.WriteReceipt;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
class LifecycleController {
    record Ack(String regionId, long revision) {}

    record Mode(UUID requestId, String mode) {}

    private final RegionIdentity regionIdentity;
    private final AcknowledgeRegionalBarrierUseCase acknowledgeRegionalBarrierUseCase;
    private final DeleteStoredObjectUseCase deleteStoredObjectUseCase;
    private final RevokeBucketGrantUseCase revokeBucketGrantUseCase;
    private final ChangeBucketReadModeUseCase changeBucketReadModeUseCase;

    LifecycleController(
        RegionIdentity regionIdentity,
        AcknowledgeRegionalBarrierUseCase acknowledgeRegionalBarrierUseCase,
        DeleteStoredObjectUseCase deleteStoredObjectUseCase,
        RevokeBucketGrantUseCase revokeBucketGrantUseCase,
        ChangeBucketReadModeUseCase changeBucketReadModeUseCase
    ) {
        this.regionIdentity = regionIdentity;
        this.acknowledgeRegionalBarrierUseCase = acknowledgeRegionalBarrierUseCase;
        this.deleteStoredObjectUseCase = deleteStoredObjectUseCase;
        this.revokeBucketGrantUseCase = revokeBucketGrantUseCase;
        this.changeBucketReadModeUseCase = changeBucketReadModeUseCase;
    }

    @PostMapping("/internal/v1/operations/{id}/acks")
    void ack(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody Ack ack
    ) {
        var region = regionIdentity.region(jwt);
        if (!region.equals(ack.regionId())) {
            throw new AccessDeniedException("ACK belongs to another region");
        }
        acknowledgeRegionalBarrierUseCase.execute(
            id,
            region,
            ack.revision()
        );
    }

    @DeleteMapping("/v1/buckets/{bucket}/object")
    ResponseEntity<WriteReceipt> delete(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucket,
        @RequestParam String key,
        @RequestHeader("X-Operation-Id") UUID operation,
        @RequestHeader(value = "X-Expected-Revision", required = false) UUID expected
    ) {
        return receipt(
                deleteStoredObjectUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    bucket,
                    key,
                    operation,
                    expected
                ));
    }

    @DeleteMapping("/v1/buckets/{bucket}/grants/{subject}/{role}")
    ResponseEntity<WriteReceipt> revoke(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucket,
        @PathVariable UUID subject,
        @PathVariable String role,
        @RequestParam UUID requestId
    ) {
        return receipt(
                revokeBucketGrantUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    bucket,
                    subject,
                    role,
                    requestId
                ));
    }

    @PutMapping("/v1/buckets/{bucket}/read-mode")
    ResponseEntity<WriteReceipt> mode(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucket,
        @RequestBody Mode mode
    ) {
        return receipt(
                changeBucketReadModeUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    bucket,
                    mode.mode(),
                    mode.requestId()
                ));
    }

    private ResponseEntity<WriteReceipt> receipt(WriteReceipt receipt) {
        return ResponseEntity.status(
                        switch (receipt.status()) {
                            case "PENDING" -> 202;
                            case "CONFLICT" -> 409;
                            default -> 200;
                        })
                .body(receipt);
    }
}
