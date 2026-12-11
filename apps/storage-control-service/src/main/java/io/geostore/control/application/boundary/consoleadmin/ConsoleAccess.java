package io.geostore.control.application.boundary.consoleadmin;

import io.geostore.control.domain.model.BucketCapabilities;

import java.util.UUID;

public interface ConsoleAccess {
    record Actions(
        boolean createBuckets,
        boolean managePolicies,
        boolean manageRegions,
        boolean manageAccounts,
        BucketCapabilities bucket
    ) {}

    Actions forSubject(
        UUID subject,
        UUID bucketId
    );
}
