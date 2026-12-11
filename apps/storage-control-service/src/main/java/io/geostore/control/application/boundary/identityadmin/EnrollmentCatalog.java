package io.geostore.control.application.boundary.identityadmin;

import java.net.URI;
import java.util.List;
import java.util.UUID;

public interface EnrollmentCatalog {
    record Capacity(
            long freeBytes, double storageCostPerGb, double availability, double cpuCostUnit) {}

    record Request(
            UUID registrationId,
            String regionId,
            URI endpoint,
            String instanceName,
            Capacity capacity) {}

    record Instance(UUID subjectId, UUID clientId) {}

    record Region(
            String regionId,
            String endpoint,
            String state,
            long membershipRevision,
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
