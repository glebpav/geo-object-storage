package io.geostore.control.application.boundary.recovery;

import java.util.List;
import java.util.UUID;

public interface RegionRecoveryAuthority {
    record Replica(
            String regionId,
            String endpoint,
            UUID representationId,
            String physicalKey,
            String profile,
            long encodedLength,
            String encodedChecksum) {}

    record Route(
            UUID bucketId,
            String key,
            UUID revisionId,
            long catalogRevision,
            boolean deleted,
            long sourceSize,
            String contentType,
            String checksum,
            List<Replica> replicas,
            UUID barrierId) {}

    public record Grant(UUID subjectId, String role) {}

    public record Generation(UUID subjectId, long generation) {}

    public record Acl(
            UUID bucketId,
            long revision,
            List<Grant> grants,
            List<Generation> generations,
            String readMode) {}

    public record Snapshot(UUID generation, List<Acl> buckets, List<Route> objects) {}

    public record Proof(UUID generation, String manifest) {}

    public record Admission(boolean admitted, long membershipRevision) {}

    Snapshot snapshot(String region);

    Admission admit(
        String region,
        Proof proof
    );
}
