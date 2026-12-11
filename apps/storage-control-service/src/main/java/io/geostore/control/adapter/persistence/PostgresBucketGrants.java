package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.BucketGrants;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

@Repository
class PostgresBucketGrants implements BucketGrants {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    PostgresBucketGrants(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public long grant(
        UUID bucket,
        UUID actor,
        UUID subject,
        String role
    ) {
        var revision =
                jdbcClient
                        .sql("SELECT acl_revision FROM bucket WHERE id=? FOR UPDATE")
                        .param(bucket)
                        .query(Long.class)
                        .optional();
        if (revision.isEmpty()
                || !jdbcClient
                        .sql(
                                """
                                SELECT EXISTS(SELECT 1 FROM bucket_grant WHERE bucket_id=? AND subject_id=? AND role_key='BUCKET_ADMIN')
                                """)
                        .params(
                            bucket,
                            actor
                        )
                        .query(Boolean.class)
                        .single()) {
            throw new AccessDeniedException("Bucket administration required");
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
        if (changed == 0) {
            return revision.get();
        }
        long next = revision.get() + 1;
        jdbcClient.sql("UPDATE bucket SET acl_revision=? WHERE id=?").params(
            next,
            bucket
        ).update();
        var payload =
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
                    next
                );
        jdbcClient
                .sql(
                        """
                        INSERT INTO outbox(id,destination,partition_key,payload,created_at)
                        VALUES (?,'bucket.permissions',?,?,now())
                        """)
                .params(
                    UUID.randomUUID(),
                    bucket.toString(),
                    objectMapper.writeValueAsString(payload)
                )
                .update();
        return next;
    }
}
