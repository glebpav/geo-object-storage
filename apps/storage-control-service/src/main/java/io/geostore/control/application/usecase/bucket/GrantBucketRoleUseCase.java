package io.geostore.control.application.usecase.bucket;

import io.geostore.control.application.boundary.BucketGrants;

import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.UUID;

@Service
public class GrantBucketRoleUseCase {
    private static final Set<String> ROLES =
            Set.of(
                "BUCKET_ADMIN",
                "READER",
                "EDITOR",
                "LIST",
                "SHARE",
                "DELETE",
                "PLAN_VIEWER",
                "OPERATOR"
            );
    private final BucketGrants bucketGrants;

    public GrantBucketRoleUseCase(BucketGrants bucketGrants) {
        this.bucketGrants = bucketGrants;
    }

    public long execute(
        UUID bucketId,
        UUID actor,
        UUID subject,
        String role,
        UUID requestId
    ) {
        if (!ROLES.contains(role)) {
            throw new IllegalArgumentException("Unknown bucket role");
        }
        return bucketGrants.grant(
            bucketId,
            actor,
            subject,
            role,
            requestId
        );
    }
}
