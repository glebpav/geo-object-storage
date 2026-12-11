package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.BucketGrants;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

@Repository
class PostgresBucketGrants implements BucketGrants {
    private final JdbcClient jdbcClient;
    private final CatalogCommands catalogCommands;
    private final CatalogOutbox catalogOutbox;

    PostgresBucketGrants(
        JdbcClient jdbcClient,
        CatalogCommands catalogCommands,
        CatalogOutbox catalogOutbox
    ) {
        this.jdbcClient = jdbcClient;
        this.catalogCommands = catalogCommands;
        this.catalogOutbox = catalogOutbox;
    }

    @Override
    @Transactional
    public long grant(
        UUID bucket,
        UUID actor,
        UUID subject,
        String role,
        UUID requestId
    ) {
        long revision = catalogCommands.lockForBucketAdmin(
            bucket,
            actor
        );
        UUID operation = catalogCommands.begin(
            actor,
            bucket,
            subject + "/" + role,
            requestId,
            "GRANT",
            null
        );
        if (operation == null) {
            return jdbcClient.sql("""
                    SELECT result_acl_revision FROM catalog_operation
                    WHERE owner_id=? AND client_operation_id=?
                    """).params(
                        actor,
                        requestId
                    ).query(Long.class).single();
        }
        int changed =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO bucket_grant VALUES (?,?,?) ON CONFLICT DO NOTHING
                                """)
                        .params(
                            bucket,
                            subject,
                            role
                        )
                        .update();
        if (changed > 0) {
            revision++;
            jdbcClient.sql("UPDATE bucket SET acl_revision=? WHERE id=?").params(
                revision,
                bucket
            ).update();
            catalogOutbox.enqueue(
                "bucket.permissions",
                bucket.toString(),
                Map.of(
                    "bucketId",
                    bucket,
                    "subjectId",
                    subject,
                    "role",
                    role,
                    "action",
                    "GRANT",
                    "revision",
                    revision
                )
            );
        }
        jdbcClient.sql("UPDATE catalog_operation SET status='SUCCEEDED',result_acl_revision=? WHERE id=?")
                .params(
                    revision,
                    operation
                ).update();
        return revision;
    }
}
