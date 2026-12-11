package io.geostore.control.application.boundary;

import java.util.UUID;

public interface Placement {
    record Worker(String region, UUID instance, UUID processRunId) {}

    record Attempt(
            UUID stepId,
            UUID planId,
            UUID revisionId,
            long attemptNo,
            String kind,
            String targetRegion,
            String sourceRegion,
            String sourcePhysicalKey,
            String sourceProfile,
            long sourceSize,
            String checksum,
            String targetProfile,
            UUID representationId,
            String physicalKey,
            boolean done) {}

    record Result(
            long attemptNo,
            UUID representationId,
            String physicalKey,
            long encodedLength,
            String encodedChecksum,
            String profile,
            String checksum,
            boolean sourceReadFinished,
            boolean success) {}

    Attempt claim(
        Worker worker,
        UUID stepId
    );

    void renew(
        Worker worker,
        UUID stepId,
        long attempt
    );

    void release(
        Worker worker,
        UUID stepId,
        long attempt
    );

    void complete(
        Worker worker,
        UUID stepId,
        Result result
    );
}
