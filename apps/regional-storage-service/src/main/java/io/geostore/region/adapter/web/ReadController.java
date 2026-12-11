package io.geostore.region.adapter.web;

import io.geostore.region.adapter.scheduling.ReadTelemetry;
import io.geostore.region.adapter.scheduling.ReplicaAuditor;
import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.application.boundary.RepresentationSource;
import io.geostore.region.application.usecase.read.GetObjectUseCase;
import io.geostore.region.domain.model.CatalogRecord;
import io.geostore.region.domain.model.PhysicalReadFailure;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
public class ReadController {
    private final GetObjectUseCase getObjectUseCase;
    private final RepresentationSource representationSource;
    private final ReadCatalog readCatalog;
    private final ObjectMapper objectMapper;
    private final ReadTelemetry readTelemetry;
    private final ReplicaAuditor replicaAuditor;
    private final String regionId;

    public ReadController(
        GetObjectUseCase getObjectUseCase,
        RepresentationSource representationSource,
        ReadCatalog readCatalog,
        ObjectMapper objectMapper,
        ReadTelemetry readTelemetry,
        ReplicaAuditor replicaAuditor,
        @Value("${REGION_ID}") String regionId
    ) {
        this.getObjectUseCase = getObjectUseCase;
        this.representationSource = representationSource;
        this.readCatalog = readCatalog;
        this.objectMapper = objectMapper;
        this.readTelemetry = readTelemetry;
        this.replicaAuditor = replicaAuditor;
        this.regionId = regionId;
    }

    @GetMapping("/v1/buckets/{bucketId}/object")
    public void get(
        @PathVariable UUID bucketId,
        @RequestParam String key,
        @RequestParam(defaultValue = "false") boolean refresh,
        @RequestParam(defaultValue = "false") boolean routeOnly,
        @RequestHeader(value = "X-Expected-Revision", required = false) UUID expectedRevision,
        @RequestHeader(value = "X-Expected-Representation", required = false)
                    UUID expectedRepresentation,
        @RequestHeader(value = "X-Expected-Encoded-Checksum", required = false)
                    String expectedChecksum,
        @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
        @RequestHeader(value = "X-Logical-Read-Id", required = false) UUID logicalReadId,
        @RequestHeader(value = "X-Read-Origin", required = false) String requestedOrigin,
        @AuthenticationPrincipal Jwt jwt,
        HttpServletResponse response
    )
            throws IOException {
        UUID subjectId = UUID.fromString(jwt.getSubject());
        UUID readId = logicalReadId == null ? UUID.randomUUID() : logicalReadId;
        boolean origin = requestedOrigin == null || regionId.equals(requestedOrigin);
        var admission =
                getObjectUseCase.execute(
                    bucketId,
                    key,
                    subjectId,
                    refresh,
                    expectedRevision,
                    expectedRepresentation,
                    expectedChecksum
                );
        response.setHeader(
            HttpHeaders.CACHE_CONTROL,
            "no-store"
        );
        try {
            if (routeOnly || admission.replica() == null) {
                readTelemetry.observe(
                    admission.record().revisionId(),
                    subjectId,
                    readId,
                    origin,
                    false
                );
                response.setHeader(
                    "X-Storage-Response",
                    "route"
                );
                response.setContentType("application/json");
                objectMapper.writeValue(
                    response.getOutputStream(),
                    PublicRoute.from(admission.record())
                );
            } else {
                stream(
                    admission,
                    range,
                    response,
                    () ->
                                readTelemetry.observe(
                                    admission.record().revisionId(),
                                    subjectId,
                                    readId,
                                    origin,
                                    true
                                )
                );
            }
        } finally {
            if (admission.readId() != null) {
                readCatalog.release(admission.readId());
            }
        }
    }

    private void stream(
        ReadCatalog.Admission admission,
        String rawRange,
        HttpServletResponse response,
        Runnable served
    )
            throws IOException {
        var record = admission.record();
        var replica = admission.replica();
        long length = replica.encodedLength();
        long first = 0;
        long last = length - 1;
        if (rawRange != null) {
            try {
                var ranges = HttpRange.parseRanges(rawRange);
                if (ranges.size() != 1 || length == 0) {
                    throw new IllegalArgumentException();
                }
                first = ranges.getFirst().getRangeStart(length);
                last = ranges.getFirst().getRangeEnd(length);
                if (first < 0 || first >= length || last < first) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException error) {
                response.setHeader(
                    "Content-Range",
                    "bytes */" + length
                );
                throw new ResponseStatusException(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
            }
        }
        String storeRange = rawRange == null ? null : "bytes=" + first + "-" + last;
        try (var input = representationSource.open(
            replica.physicalKey(),
            storeRange
        )) {
            response.setStatus(rawRange == null ? 200 : 206);
            response.setHeader(
                "Accept-Ranges",
                "bytes"
            );
            response.setHeader(
                "X-Storage-Response",
                "data"
            );
            response.setHeader(
                "X-Revision-Id",
                record.revisionId().toString()
            );
            response.setHeader(
                "X-Representation-Id",
                replica.representationId().toString()
            );
            response.setHeader(
                "X-Profile",
                replica.profile()
            );
            response.setHeader(
                "X-Source-Size",
                Long.toString(record.sourceSize())
            );
            response.setHeader(
                "X-Checksum",
                record.checksum()
            );
            response.setHeader(
                "X-Encoded-Length",
                Long.toString(length)
            );
            response.setHeader(
                "X-Encoded-Checksum",
                replica.encodedChecksum()
            );
            response.setContentType(record.contentType());
            response.setContentLengthLong(last - first + 1);
            if (rawRange != null) {
                response.setHeader(
                    "Content-Range",
                    "bytes " + first + "-" + last + "/" + length
                );
            }
            // Count a read only after its first successful write; empty objects have a confirmed
            // empty response.
            var output = response.getOutputStream();
            if (length > 0) {
                byte[] firstChunk = input.readNBytes((int) Math.min(
                    last - first + 1,
                    8192
                ));
                if (firstChunk.length == 0)
                    throw new java.io.EOFException("Representation ended before first byte");
                output.write(firstChunk);
            }
            served.run();
            input.transferTo(output);
        } catch (PhysicalReadFailure error) {
            if (error.isMissing()) {
                replicaAuditor.suspect(
                    record.revisionId(),
                    replica
                );
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "ROUTE_STALE",
                    error
                );
            }
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Object store unavailable",
                error
            );
        }
    }

    private record PublicRoute(
            UUID bucketId,
            String key,
            UUID revisionId,
            long catalogRevision,
            long sourceSize,
            String contentType,
            String checksum,
            List<PublicReplica> replicas) {
        static PublicRoute from(CatalogRecord record) {
            return new PublicRoute(
                record.bucketId(),
                record.key(),
                record.revisionId(),
                record.catalogRevision(),
                record.sourceSize(),
                record.contentType(),
                record.checksum(),
                record.replicas().stream().map(PublicReplica::from).toList()
            );
        }
    }

    private record PublicReplica(
            String regionId,
            String endpoint,
            UUID representationId,
            String profile,
            long encodedLength,
            String encodedChecksum) {
        static PublicReplica from(CatalogRecord.Replica replica) {
            return new PublicReplica(
                replica.regionId(),
                replica.endpoint(),
                replica.representationId(),
                replica.profile(),
                replica.encodedLength(),
                replica.encodedChecksum()
            );
        }
    }
}
