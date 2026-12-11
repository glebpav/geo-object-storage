package io.geostore.region.adapter.web;

import io.geostore.region.adapter.scheduling.ReadTelemetry;
import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.application.boundary.RepresentationSource;
import io.geostore.region.application.usecase.read.OpenBrowserLinkUseCase;
import io.geostore.region.domain.model.PhysicalReadFailure;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

@RestController
public class BrowserDownloadController {
    private final OpenBrowserLinkUseCase openBrowserLinkUseCase;
    private final RepresentationSource representationSource;
    private final ReadCatalog readCatalog;
    private final ReadTelemetry readTelemetry;

    public BrowserDownloadController(
        OpenBrowserLinkUseCase openBrowserLinkUseCase,
        RepresentationSource representationSource,
        ReadCatalog readCatalog,
        ReadTelemetry readTelemetry
    ) {
        this.openBrowserLinkUseCase = openBrowserLinkUseCase;
        this.representationSource = representationSource;
        this.readCatalog = readCatalog;
        this.readTelemetry = readTelemetry;
    }

    @GetMapping("/public/v1/download")
    public void download(
        @RequestParam String ticket,
        @RequestHeader(value = "Accept-Encoding", required = false) String encoding,
        HttpServletResponse response
    )
            throws IOException {
        response.setHeader(
            HttpHeaders.CACHE_CONTROL,
            "no-store"
        );
        response.setHeader(
            "Referrer-Policy",
            "no-referrer"
        );
        var opened = openBrowserLinkUseCase.execute(ticket);
        var admission = opened.admission();
        var replica = admission.replica();
        if (replica == null) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Reopen the original URL"
            );
        }
        try {
            boolean gzip = BrowserEncoding.sendGzip(
                encoding,
                replica.profile()
            );
            String key = admission.record().key();
            String filename =
                    key.substring(key.lastIndexOf('/') + 1).replaceAll(
                        "[\\p{Cntrl}\\\\]",
                        "_"
                    );
            var attachment =
                    ContentDisposition.attachment()
                            .filename(
                                filename.isEmpty() ? "download" : filename,
                                StandardCharsets.UTF_8
                            )
                            .build();
            response.setHeader(
                HttpHeaders.CONTENT_DISPOSITION,
                attachment.toString()
            );
            response.setHeader(
                HttpHeaders.VARY,
                "Accept-Encoding"
            );
            response.setHeader(
                "X-Content-Type-Options",
                "nosniff"
            );
            if (gzip) {
                response.setHeader(
                    HttpHeaders.CONTENT_ENCODING,
                    "gzip"
                );
            }
            response.setContentType(admission.record().contentType());
            response.setContentLengthLong(
                    gzip ? replica.encodedLength() : admission.record().sourceSize());
            try (var raw = representationSource.open(
                replica.physicalKey(),
                null
            );
                    var decoded =
                            switch (replica.profile()) {
                                case "NONE" -> raw;
                                case "GZIP" -> gzip ? raw : new GZIPInputStream(raw);
                                default ->
                                        throw new ResponseStatusException(
                                            HttpStatus.SERVICE_UNAVAILABLE,
                                            "Unknown profile"
                                        );
                            }) {
                ObservedResponse.transfer(
                        decoded,
                        response.getOutputStream(),
                        gzip ? replica.encodedLength() : admission.record().sourceSize(),
                        () -> readTelemetry.observeBrowser(
                                admission.record().revisionId(),
                                opened.logicalReadId(),
                                opened.originRegion()
                        )
                );
            } catch (PhysicalReadFailure failure) {
                throw new ResponseStatusException(
                    failure.isMissing() ? HttpStatus.CONFLICT : HttpStatus.SERVICE_UNAVAILABLE,
                    "Representation unavailable"
                );
            }
        } finally {
            readCatalog.release(admission.readId());
        }
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public org.springframework.http.ResponseEntity<Void> denied() {
        return org.springframework.http.ResponseEntity.status(HttpStatus.FORBIDDEN)
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .build();
    }
}
