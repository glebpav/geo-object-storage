package io.geostore.control.domain.model;

import java.util.Collection;

public record BucketCapabilities(
    boolean listObjects,
    boolean readObjects,
    boolean shareObjects,
    boolean viewPlacement,
    boolean manageAccess
) {
    public static BucketCapabilities from(Collection<String> roles) {
        boolean admin = roles.contains("BUCKET_ADMIN");
        boolean read = admin || roles.contains("READER") || roles.contains("EDITOR");
        return new BucketCapabilities(
            admin || roles.contains("LIST"),
            read,
            admin || read && roles.contains("SHARE"),
            admin || roles.contains("OPERATOR") || roles.contains("PLAN_VIEWER"),
            admin
        );
    }
}
