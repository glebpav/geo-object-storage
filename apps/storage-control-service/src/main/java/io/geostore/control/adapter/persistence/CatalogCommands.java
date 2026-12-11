package io.geostore.control.adapter.persistence;

import io.geostore.control.domain.model.CatalogCommandConflict;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class CatalogCommands {
    private final JdbcClient jdbcClient;

    CatalogCommands(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    long lockForBucketAdmin(
        UUID bucket,
        UUID actor
    ) {
        var revision = jdbcClient.sql("SELECT acl_revision FROM bucket WHERE id=? FOR UPDATE")
                .param(bucket)
                .query(Long.class)
                .optional();
        if (revision.isEmpty() || !jdbcClient.sql("""
                SELECT EXISTS (
                    SELECT FROM bucket_grant WHERE bucket_id=? AND subject_id=? AND role_key='BUCKET_ADMIN'
                )
                """).params(
                    bucket,
                    actor
                ).query(Boolean.class).single()) {
            throw new AccessDeniedException("Bucket administration required");
        }
        return revision.get();
    }

    UUID begin(
        UUID owner,
        UUID bucket,
        String key,
        UUID request,
        String kind,
        UUID expected
    ) {
        UUID op = UUID.randomUUID();
        int changed =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO catalog_operation(id,client_operation_id,owner_id,bucket_id,object_key,kind,expected_revision_id,
                                  status,content_fingerprint,created_at) VALUES (?,?,?,?,?,?,?,'NEW','',now())
                                ON CONFLICT(owner_id,client_operation_id) DO NOTHING
                                """)
                        .params(
                            op,
                            request,
                            owner,
                            bucket,
                            key,
                            kind,
                            expected
                        )
                        .update();
        if (changed == 0) {
            boolean same =
                    jdbcClient
                            .sql(
                                    """
                                    SELECT bucket_id=? AND object_key=? AND kind=? AND expected_revision_id IS NOT DISTINCT FROM ?
                                    FROM catalog_operation WHERE owner_id=? AND client_operation_id=?
                                    """)
                            .params(
                                bucket,
                                key,
                                kind,
                                expected,
                                owner,
                                request
                            )
                            .query(Boolean.class)
                            .single();
            if (!same) {
                throw new CatalogCommandConflict();
            }
            return null;
        }
        return op;
    }
}
