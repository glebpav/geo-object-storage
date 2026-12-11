package io.geostore.region.adapter.web;

import io.geostore.region.application.usecase.probe.MeasureUploadUseCase;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

@RestController
public class ProbeController {
    private final MeasureUploadUseCase measureUploadUseCase;

    public ProbeController(MeasureUploadUseCase measureUploadUseCase) {
        this.measureUploadUseCase = measureUploadUseCase;
    }

    @PostMapping("/v1/buckets/{bucketId}/probes")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void probe(
        @PathVariable UUID bucketId,
        @AuthenticationPrincipal Jwt jwt,
        HttpServletRequest request
    )
            throws IOException, NoSuchAlgorithmException {
        measureUploadUseCase.execute(
            bucketId,
            UUID.fromString(jwt.getSubject()),
            request.getContentLengthLong(),
            request.getInputStream()
        );
    }
}
