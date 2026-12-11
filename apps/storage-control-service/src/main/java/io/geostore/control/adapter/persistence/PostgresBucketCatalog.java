package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.BucketCatalog;
import io.geostore.control.domain.model.Bucket;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
class PostgresBucketCatalog implements BucketCatalog {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    PostgresBucketCatalog(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public Bucket create(
        UUID actor,
        UUID requestId,
        String name
    ) {
        if (!jdbcClient
                .sql(
                        """
                        SELECT EXISTS(SELECT 1 FROM system_grant WHERE subject_id=? AND permission_key='CREATE_BUCKET')
                        """)
                .param(actor)
                .query(Boolean.class)
                .single()) {
            throw new AccessDeniedException("Bucket creation requires a system grant");
        }

        UUID id = UUID.randomUUID();
        int inserted =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision)
                                VALUES (?,?,?,?,now(),1) ON CONFLICT DO NOTHING
                                """)
                        .params(
                            id,
                            name,
                            actor,
                            requestId
                        )
                        .update();
        if (inserted == 0) {
            return jdbcClient
                    .sql(
                            """
                            SELECT id,name FROM bucket WHERE created_by=? AND request_id=? AND name=?
                            """)
                    .params(
                        actor,
                        requestId,
                        name
                    )
                    .query(Bucket.class)
                    .optional()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
        }
        jdbcClient
                .sql(
                        """
                        INSERT INTO bucket_grant(bucket_id,subject_id,role_key) VALUES (?,?,'BUCKET_ADMIN')
                        """)
                .params(
                    id,
                    actor
                )
                .update();
        var event =
                Map.of(
                    "bucketId",
                    id,
                    "subjectId",
                    actor,
                    "role",
                    "BUCKET_ADMIN",
                    "revision",
                    1,
                    "action",
                    "GRANT"
                );
        jdbcClient
                .sql(
                        """
                        INSERT INTO outbox(id,destination,partition_key,payload,created_at)
                        VALUES (?,'bucket.permissions',?,?,now())
                        """)
                .params(
                    UUID.randomUUID(),
                    id.toString(),
                    objectMapper.writeValueAsString(event)
                )
                .update();
        return new Bucket(
            id,
            name
        );
    }

    @Override
    public List<Bucket> list(UUID actor) {
        return jdbcClient
                .sql(
                        """
                        SELECT b.id,b.name FROM bucket b WHERE EXISTS (
                          SELECT 1 FROM bucket_grant g WHERE g.bucket_id=b.id AND g.subject_id=?
                        ) ORDER BY b.name
                        """)
                .param(actor)
                .query(Bucket.class)
                .list();
    }
}
