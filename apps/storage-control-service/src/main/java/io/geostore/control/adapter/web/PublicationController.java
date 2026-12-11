package io.geostore.control.adapter.web;

import io.geostore.control.application.usecase.object.GetPublicationStatusUseCase;
import io.geostore.control.application.usecase.object.RegisterFirstCopyUseCase;
import io.geostore.control.domain.model.FirstCopy;
import io.geostore.control.domain.model.WriteReceipt;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
class PublicationController {
    private final RegisterFirstCopyUseCase registerFirstCopyUseCase;
    private final GetPublicationStatusUseCase getPublicationStatusUseCase;
    private final RegionIdentity regionIdentity;

    PublicationController(
        RegisterFirstCopyUseCase registerFirstCopyUseCase,
        GetPublicationStatusUseCase getPublicationStatusUseCase,
        RegionIdentity regionIdentity
    ) {
        this.registerFirstCopyUseCase = registerFirstCopyUseCase;
        this.getPublicationStatusUseCase = getPublicationStatusUseCase;
        this.regionIdentity = regionIdentity;
    }

    @PostMapping("/internal/v1/replicas/first")
    ResponseEntity<WriteReceipt> register(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody FirstCopy copy
    ) {
        var receipt = registerFirstCopyUseCase.execute(
            regionIdentity.region(jwt),
            copy
        );
        return ResponseEntity.status("CONFLICT".equals(receipt.status()) ? 409 : 200).body(receipt);
    }

    @GetMapping("/v1/operations/{operationId}")
    ResponseEntity<WriteReceipt> status(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID operationId
    ) {
        return ResponseEntity.of(
                getPublicationStatusUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    operationId
                ));
    }
}
