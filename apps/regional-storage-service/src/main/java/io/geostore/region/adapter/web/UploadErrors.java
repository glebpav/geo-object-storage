package io.geostore.region.adapter.web;

import io.geostore.region.domain.model.UploadRejected;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.io.IOException;

@RestControllerAdvice(assignableTypes = {MultipartController.class, ProbeController.class})
class UploadErrors {
    @ExceptionHandler(UploadRejected.class)
    void rejected(
        UploadRejected error,
        HttpServletResponse response
    ) throws IOException {
        HttpStatus status = switch (error.reason()) {
            case INVALID_PART, PROBE_LENGTH_MISMATCH -> HttpStatus.BAD_REQUEST;
            case SESSION_CONFLICT -> HttpStatus.CONFLICT;
            case UNKNOWN_SESSION -> HttpStatus.NOT_FOUND;
            case ASSEMBLED_CHECKSUM_MISMATCH -> HttpStatus.UNPROCESSABLE_CONTENT;
            case PROBE_TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
        };
        response.sendError(
            status.value(),
            error.getMessage()
        );
    }
}
