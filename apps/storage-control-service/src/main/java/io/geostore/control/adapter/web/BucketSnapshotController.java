package io.geostore.control.adapter.web;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/buckets")
class BucketSnapshotController {
    record Grant(UUID subjectId, String role) {}
    record Snapshot(UUID bucketId, long revision, List<Grant> grants) {}

    private final RegionIdentity regionIdentity;
    private final JdbcClient jdbcClient;

    BucketSnapshotController(
            RegionIdentity regionIdentity,
            JdbcClient jdbcClient
    ) {
        this.regionIdentity = regionIdentity;
        this.jdbcClient = jdbcClient;
    }

    @GetMapping("/{bucketId}/permissions")
    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    Snapshot snapshot(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID bucketId
    ) {
        regionIdentity.region(jwt);
        long revision = jdbcClient.sql("SELECT acl_revision FROM bucket WHERE id=?")
                .param(bucketId).query(Long.class).single();
        var grants = jdbcClient.sql("""
                SELECT subject_id AS "subjectId", role_key AS "role" FROM bucket_grant WHERE bucket_id=?
                """).param(bucketId).query(Grant.class).list();
        return new Snapshot(bucketId, revision, grants);
    }
}
