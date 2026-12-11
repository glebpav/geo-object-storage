package io.geostore.control.adapter.web;

import io.geostore.control.application.usecase.bucket.CreateBucketUseCase;
import io.geostore.control.application.usecase.bucket.ListBucketsUseCase;
import io.geostore.control.domain.model.Bucket;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/buckets")
class BucketController {
    record CreateBucket(UUID requestId, String name) {}

    private final CreateBucketUseCase createBucketUseCase;
    private final ListBucketsUseCase listBucketsUseCase;

    BucketController(
        CreateBucketUseCase createBucketUseCase,
        ListBucketsUseCase listBucketsUseCase
    ) {
        this.createBucketUseCase = createBucketUseCase;
        this.listBucketsUseCase = listBucketsUseCase;
    }

    @GetMapping
    java.util.Map<String, List<Bucket>> list(@AuthenticationPrincipal Jwt jwt) {
        return java.util.Map.of(
            "items",
            listBucketsUseCase.execute(UUID.fromString(jwt.getSubject()))
        );
    }

    @PostMapping
    Bucket create(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody CreateBucket command
    ) {
        if (command.requestId() == null) {
            throw new IllegalArgumentException("Missing requestId");
        }
        return createBucketUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            command.requestId(),
            command.name()
        );
    }
}
