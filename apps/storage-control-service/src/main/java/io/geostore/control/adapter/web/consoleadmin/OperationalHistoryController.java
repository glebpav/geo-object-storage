package io.geostore.control.adapter.web.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
class OperationalHistoryController {
    private final OperationalHistory operationalHistory;

    OperationalHistoryController(OperationalHistory operationalHistory) {
        this.operationalHistory = operationalHistory;
    }

    record Items<T>(List<T> items) {}

    record Visibility(String mode) {}
    @GetMapping("/v1/buckets/{bucketId}/read-mode")
    Visibility mode(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID bucketId) {
        return new Visibility(operationalHistory.mode(UUID.fromString(jwt.getSubject()),bucketId));
    }

    @GetMapping("/v1/admin/operations")
    Items<OperationalHistory.Entry> search(
        @AuthenticationPrincipal Jwt jwt,
        @RequestParam(required = false) UUID bucketId,
        @RequestParam(required = false) String key,
        @RequestParam(required = false) String regionId
    ) {
        return new Items<>(
                operationalHistory.search(
                    UUID.fromString(jwt.getSubject()),
                    bucketId,
                    key,
                    regionId
                ));
    }

    @GetMapping("/v1/buckets/{bucketId}/grants")
    Items<OperationalHistory.Grant> grants(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucketId
    ) {
        return new Items<>(operationalHistory.grants(
            UUID.fromString(jwt.getSubject()),
            bucketId
        ));
    }
}
