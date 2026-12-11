package io.geostore.control.application.boundary.identityadmin;

import java.net.URI;
import java.util.List;
import java.util.UUID;

public interface EnrollmentCatalog {
    record Capacity(
            long freeBytes, double storageCostPerGb, double availability, double cpuCostUnit) {}

    record NetworkEstimate(
        Double latencyMs,
        Double transferCostPerGb
    ) {
        public NetworkEstimate {
            if (latencyMs == null || !Double.isFinite(latencyMs) || latencyMs < 0
                    || transferCostPerGb == null || !Double.isFinite(transferCostPerGb)
                    || transferCostPerGb < 0) {
                throw new IllegalArgumentException("Invalid link latency or transfer price");
            }
        }
    }

    record PeerLink(
            String peerRegion,
            NetworkEstimate outbound,
            NetworkEstimate inbound
    ) {
        public PeerLink {
            if (peerRegion == null || outbound == null || inbound == null) {
                throw new IllegalArgumentException("A peer link requires estimates in both directions");
            }
        }
    }

    record Request(
            UUID registrationId,
            String regionId,
            URI endpoint,
            String instanceName,
            Capacity capacity,
            List<PeerLink> links) {
        public Request {
            if (links != null && links.stream().anyMatch(java.util.Objects::isNull)) {
                throw new IllegalArgumentException("Missing peer link");
            }
            links = links == null ? List.of() : List.copyOf(links);
        }

        public void validateRegion() {
            if (regionId == null
                    || !regionId.matches("[A-Za-z][A-Za-z0-9-]{0,47}")
                    || endpoint == null
                    || !"https".equals(endpoint.getScheme())
                    || endpoint.getHost() == null
                    || endpoint.getUserInfo() != null
                    || endpoint.getFragment() != null
                    || endpoint.getQuery() != null
                    || !endpoint.getPath().isEmpty() && !endpoint.getPath().equals("/")) {
                throw new IllegalArgumentException("Invalid region, instance or public HTTPS endpoint");
            }
            if (capacity != null
                    && (capacity.freeBytes() <= 0
                            || !Double.isFinite(capacity.storageCostPerGb())
                            || capacity.storageCostPerGb() < 0
                            || !Double.isFinite(capacity.availability())
                            || capacity.availability() <= 0
                            || capacity.availability() > 1
                            || !Double.isFinite(capacity.cpuCostUnit())
                            || capacity.cpuCostUnit() < 0)) {
                throw new IllegalArgumentException("Invalid initial model inputs");
            }
        }
    }

    record Instance(UUID subjectId, UUID clientId) {}

    record Region(
            String regionId,
            String endpoint,
            String state,
            long membershipRevision,
            List<String> connectedPeers,
            List<Instance> instances) {}

    void requireAccountAdmin(UUID actor);

    void requireRegionAdmin(UUID actor);

    void addRegion(Request region);

    void begin(Request request);

    void bind(
        UUID registrationId,
        UUID subjectId,
        UUID clientId
    );

    List<Region> regions();

    boolean hasInstance(
        String region,
        UUID clientId
    );

    final class Denied extends RuntimeException {}

    final class Conflict extends RuntimeException {}
}
