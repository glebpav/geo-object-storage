package io.geostore.region.adapter.control;

import io.geostore.region.application.boundary.ReplicaPublisher;
import io.geostore.region.domain.model.VerifiedUpload;
import io.geostore.region.domain.model.WriteResult;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Component
public class HttpReplicaPublisher implements ReplicaPublisher {
    private final ControlClient controlClient;
    private final ObjectMapper objectMapper;

    public HttpReplicaPublisher(
        ControlClient controlClient,
        ObjectMapper objectMapper
    ) {
        this.controlClient = controlClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public WriteResult publish(VerifiedUpload verifiedUpload) {
        var upload = verifiedUpload.upload();
        var registration =
                new FirstCopy(
                    upload.ownerId(),
                    upload.operationId(),
                    upload.bucketId(),
                    upload.key(),
                    upload.expectedRevision(),
                    verifiedUpload.representationId(),
                    verifiedUpload.physicalKey(),
                    verifiedUpload.sourceSize(),
                    upload.contentType(),
                    verifiedUpload.checksum(),
                    "NONE",
                    verifiedUpload.sourceSize(),
                    verifiedUpload.checksum()
                );
        try {
            WriteResult result =
                    controlClient
                            .api()
                            .post()
                            .uri("/internal/v1/replicas/first")
                            .body(registration)
                            .retrieve()
                            .body(WriteResult.class);
            if (result == null || result.operationId() == null) {
                throw new IllegalStateException("Missing publication receipt");
            }
            return result;
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 409) {
                WriteResult conflict =
                        objectMapper.readValue(
                            error.getResponseBodyAsByteArray(),
                            WriteResult.class
                        );
                if (conflict != null && "CONFLICT".equals(conflict.status())) {
                    return conflict;
                }
            }
            if (error.getStatusCode().is5xxServerError()) {
                return pending(verifiedUpload);
            }
            throw error;
        } catch (org.springframework.web.client.ResourceAccessException unavailable) {
            return pending(verifiedUpload);
        }
    }

    private WriteResult pending(VerifiedUpload upload) {
        return new WriteResult(
            upload.upload().operationId(),
            null,
            "PENDING",
            null,
            upload.upload().expectedRevision(),
            null
        );
    }

    private record FirstCopy(
            UUID ownerId,
            UUID operationId,
            UUID bucketId,
            String key,
            UUID expectedRevision,
            UUID representationId,
            String physicalKey,
            long sourceSize,
            String contentType,
            String checksum,
            String profile,
            long encodedLength,
            String encodedChecksum) {}
}
