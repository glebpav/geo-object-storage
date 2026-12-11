package io.geostore.region.adapter.web;

import io.geostore.region.application.usecase.upload.PutObjectUseCase;
import io.geostore.region.domain.model.Upload;
import io.geostore.region.domain.model.WriteResult;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.UUID;

@RestController
public class UploadController {
    private final PutObjectUseCase putObjectUseCase;

    public UploadController(PutObjectUseCase putObjectUseCase) {
        this.putObjectUseCase = putObjectUseCase;
    }

    @PutMapping("/v1/buckets/{bucketId}/object")
    public ResponseEntity<WriteResult> put(
        @PathVariable UUID bucketId,
        @RequestParam String key,
        @RequestHeader("X-Operation-Id") UUID operationId,
        @RequestHeader(value = "X-Expected-Revision", required = false) UUID expectedRevision,
        @AuthenticationPrincipal Jwt jwt,
        HttpServletRequest request
    )
            throws IOException {
        var upload =
                new Upload(
                    UUID.fromString(jwt.getSubject()),
                    operationId,
                    bucketId,
                    key,
                    expectedRevision,
                    request.getContentType()
                );
        WriteResult result =
                putObjectUseCase.execute(
                    upload,
                    request.getInputStream(),
                    request.getContentLengthLong()
                );
        return ResponseEntity.status(
                        switch (result.status()) {
                            case "SUCCEEDED" -> HttpStatus.OK;
                            case "PENDING" -> HttpStatus.ACCEPTED;
                            case "CONFLICT" -> HttpStatus.CONFLICT;
                            default ->
                                    throw new IllegalStateException("Unknown publication result");
                        })
                .body(result);
    }
}
