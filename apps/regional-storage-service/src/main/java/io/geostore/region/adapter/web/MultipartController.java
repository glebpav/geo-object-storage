package io.geostore.region.adapter.web;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.usecase.access.CheckBucketAccessUseCase;
import io.geostore.region.application.usecase.multipart.*;
import io.geostore.region.domain.model.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/v1/buckets/{bucketId}/uploads")
public class MultipartController {
    public record Open(
            UUID attemptId,
            long sourceBytes,
            int partBytes,
            String sourceChecksum,
            String contentType) {}

    private final CheckBucketAccessUseCase checkBucketAccessUseCase;
    private final OpenMultipartUseCase openMultipartUseCase;
    private final UploadPartUseCase uploadPartUseCase;
    private final CompleteMultipartUseCase completeMultipartUseCase;
    private final AbortMultipartUseCase abortMultipartUseCase;
    private final MultipartStatusUseCase multipartStatusUseCase;

    public MultipartController(
        CheckBucketAccessUseCase checkBucketAccessUseCase,
        OpenMultipartUseCase openMultipartUseCase,
        UploadPartUseCase uploadPartUseCase,
        CompleteMultipartUseCase completeMultipartUseCase,
        AbortMultipartUseCase abortMultipartUseCase,
        MultipartStatusUseCase multipartStatusUseCase
    ) {
        this.checkBucketAccessUseCase = checkBucketAccessUseCase;
        this.openMultipartUseCase = openMultipartUseCase;
        this.uploadPartUseCase = uploadPartUseCase;
        this.completeMultipartUseCase = completeMultipartUseCase;
        this.abortMultipartUseCase = abortMultipartUseCase;
        this.multipartStatusUseCase = multipartStatusUseCase;
    }

    @PostMapping
    public Map<String, UUID> open(
        @PathVariable UUID bucketId,
        @RequestParam String key,
        @RequestHeader("X-Operation-Id") UUID operationId,
        @RequestHeader(value = "X-Expected-Revision", required = false) UUID revision,
        @RequestBody Open body,
        @AuthenticationPrincipal Jwt jwt
    ) {
        try {
            var upload =
                    new Upload(
                        UUID.fromString(jwt.getSubject()),
                        operationId,
                        bucketId,
                        key,
                        revision,
                        body.contentType()
                    );
            var manifest =
                    new MultipartSession.Manifest(
                        body.attemptId(),
                        body.sourceBytes(),
                        body.partBytes(),
                        body.sourceChecksum()
                    );
            return Map.of(
                "sessionId",
                openMultipartUseCase.execute(
                    upload,
                    manifest
                )
            );
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Invalid upload manifest"
            );
        }
    }

    @GetMapping("/{sessionId}")
    public MultipartStatusUseCase.Status status(
        @PathVariable UUID bucketId,
        @PathVariable UUID sessionId,
        @AuthenticationPrincipal Jwt jwt
    ) {
        return multipartStatusUseCase.execute(authorize(
            bucketId,
            sessionId,
            jwt
        ));
    }

    @PutMapping("/{sessionId}/parts/{number}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void part(
        @PathVariable UUID bucketId,
        @PathVariable UUID sessionId,
        @PathVariable int number,
        @RequestHeader("X-Part-SHA256") String checksum,
        @AuthenticationPrincipal Jwt jwt,
        HttpServletRequest request
    )
            throws IOException, NoSuchAlgorithmException {
        uploadPartUseCase.execute(
            new MultipartSession.Key(
                bucketId,
                UUID.fromString(jwt.getSubject()),
                sessionId
            ),
            number,
            checksum,
            request.getContentLengthLong(),
            request.getInputStream()
        );
    }

    @PostMapping("/{sessionId}/complete")
    public ResponseEntity<WriteResult> complete(
        @PathVariable UUID bucketId,
        @PathVariable UUID sessionId,
        @AuthenticationPrincipal Jwt jwt
    ) {
        var receipt = completeMultipartUseCase.execute(authorize(
            bucketId,
            sessionId,
            jwt
        ));
        return ResponseEntity.status(
                        switch (receipt.status()) {
                            case "SUCCEEDED" -> HttpStatus.OK;
                            case "PENDING" -> HttpStatus.ACCEPTED;
                            case "CONFLICT" -> HttpStatus.CONFLICT;
                            default ->
                                    throw new IllegalStateException("Unknown publication status");
                        })
                .body(receipt);
    }

    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void abort(
        @PathVariable UUID bucketId,
        @PathVariable UUID sessionId,
        @AuthenticationPrincipal Jwt jwt
    ) {
        abortMultipartUseCase.execute(authorize(
            bucketId,
            sessionId,
            jwt
        ));
    }

    private MultipartSession.Key authorize(
        UUID bucketId,
        UUID sessionId,
        Jwt jwt
    ) {
        var key = new MultipartSession.Key(
            bucketId,
            UUID.fromString(jwt.getSubject()),
            sessionId
        );
        checkBucketAccessUseCase.execute(
            key.bucketId(),
            key.ownerId(),
            AccessRules.Action.WRITE
        );
        return key;
    }
}
