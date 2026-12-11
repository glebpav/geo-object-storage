package io.geostore.control.adapter.web;

import io.geostore.control.application.usecase.bucket.GrantBucketRoleUseCase;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/v1/buckets/{bucketId}/grants")
class GrantController {
    private final GrantBucketRoleUseCase grantBucketRoleUseCase;

    GrantController(GrantBucketRoleUseCase grantBucketRoleUseCase) {
        this.grantBucketRoleUseCase = grantBucketRoleUseCase;
    }

    @PutMapping("/{subject}/{role}")
    Map<String, Long> grant(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucketId,
        @PathVariable UUID subject,
        @PathVariable String role,
        @RequestParam UUID requestId
    ) {
        long revision =
                grantBucketRoleUseCase.execute(
                    bucketId,
                    UUID.fromString(jwt.getSubject()),
                    subject,
                    role,
                    requestId
                );
        return Map.of(
            "revision",
            revision
        );
    }
}
