package io.geostore.control.adapter.web.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;
import io.geostore.control.application.usecase.consoleadmin.*;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
class OperationalHistoryController {
    private final GetBucketReadModeUseCase getBucketReadModeUseCase;
    private final ListBucketGrantsUseCase listBucketGrantsUseCase;
    private final SearchOperationsUseCase searchOperationsUseCase;

    OperationalHistoryController(GetBucketReadModeUseCase getBucketReadModeUseCase,
        ListBucketGrantsUseCase listBucketGrantsUseCase,
        SearchOperationsUseCase searchOperationsUseCase) {
        this.getBucketReadModeUseCase = getBucketReadModeUseCase;
        this.listBucketGrantsUseCase = listBucketGrantsUseCase;
        this.searchOperationsUseCase = searchOperationsUseCase;
    }

    record Items<T>(List<T> items) {}

    record Visibility(String mode) {}
    @GetMapping("/v1/buckets/{bucketId}/read-mode")
    Visibility mode(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID bucketId
    ) {
        return new Visibility(getBucketReadModeUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            bucketId
        ));
    }

    @GetMapping("/v1/admin/operations")
    Items<OperationalHistory.Entry> search(
        @AuthenticationPrincipal Jwt jwt,
        @RequestParam(required = false) UUID bucketId,
        @RequestParam(required = false) String key,
        @RequestParam(required = false) String regionId
    ) {
        return new Items<>(
                searchOperationsUseCase.execute(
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
        return new Items<>(listBucketGrantsUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            bucketId
        ));
    }
}
