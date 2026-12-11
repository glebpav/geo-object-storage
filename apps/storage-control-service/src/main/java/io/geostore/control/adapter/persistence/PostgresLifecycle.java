package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.Lifecycle;
import io.geostore.control.application.boundary.ObjectPublications;
import io.geostore.control.domain.model.WriteReceipt;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Set;
import java.util.UUID;

@Repository
@Transactional
public class PostgresLifecycle implements Lifecycle {
    private final JdbcClient jdbcClient;
    private final ObjectPublications objectPublications;
    private final CatalogRoutes catalogRoutes;
    private final OperationBarriers operationBarriers;
    private final CatalogOutbox catalogOutbox;

    public PostgresLifecycle(
        JdbcClient jdbcClient,
        ObjectPublications objectPublications,
        CatalogRoutes catalogRoutes,
        OperationBarriers operationBarriers,
        CatalogOutbox catalogOutbox
    ) {
        this.jdbcClient = jdbcClient;
        this.objectPublications = objectPublications;
        this.catalogRoutes = catalogRoutes;
        this.operationBarriers = operationBarriers;
        this.catalogOutbox = catalogOutbox;
    }

    @Override
    public WriteReceipt delete(
        UUID owner,
        UUID bucket,
        String key,
        UUID request,
        UUID expected
    ) {
        require(
            owner,
            bucket,
            "DELETE"
        );
        UUID op = begin(
            owner,
            bucket,
            key,
            request,
            "DELETE",
            expected
        );
        if (op != null) {
            record Head(UUID current, long revision) {}
            var head =
                    jdbcClient
                            .sql(
                                    """
                                    SELECT current_revision_id AS current,catalog_revision AS revision FROM object_head
                                    WHERE bucket_id=? AND object_key=? FOR UPDATE
                                    """)
                            .params(
                                bucket,
                                key
                            )
                            .query(Head.class)
                            .optional();
            if (head.isEmpty() || head.get().current() == null) {
                throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Key does not exist"
                );
            }
            if (expected != null && !expected.equals(head.get().current())) {
                jdbcClient
                        .sql(
                                "UPDATE catalog_operation SET"
                                    + " status='CONFLICT',actual_revision_id=? WHERE id=?")
                        .params(
                            head.get().current(),
                            op
                        )
                        .update();
            } else {
                jdbcClient
                        .sql(
                                """
                                UPDATE object_head SET current_revision_id=NULL,catalog_revision=catalog_revision+1
                                WHERE bucket_id=? AND object_key=?
                                """)
                        .params(
                            bucket,
                            key
                        )
                        .update();
                jdbcClient
                        .sql("UPDATE catalog_operation SET actual_revision_id=? WHERE id=?")
                        .params(
                            head.get().current(),
                            op
                        )
                        .update();
                operationBarriers.open(
                    op,
                    head.get().revision() + 1
                );
                catalogOutbox.enqueue(
                    "catalog.events",
                    bucket + "/" + key,
                    catalogRoutes.read(
                        bucket,
                        key,
                        op
                    )
                );
            }
        }
        return objectPublications.status(
            owner,
            request
        ).orElseThrow();
    }

    @Override
    public WriteReceipt revoke(
        UUID owner,
        UUID bucket,
        UUID subject,
        String role,
        UUID request
    ) {
        require(
            owner,
            bucket,
            "BUCKET_ADMIN"
        );
        UUID op = begin(
            owner,
            bucket,
            subject + "/" + role,
            request,
            "REVOKE",
            null
        );
        if (op == null) {
            return objectPublications.status(
                owner,
                request
            ).orElseThrow();
        }
        jdbcClient
                .sql("SELECT acl_revision FROM bucket WHERE id=? FOR UPDATE")
                .param(bucket)
                .query(Long.class)
                .single();
        boolean shared = canShare(
            bucket,
            subject
        );
        int changed =
                jdbcClient
                        .sql(
                                "DELETE FROM bucket_grant WHERE bucket_id=? AND subject_id=? AND"
                                    + " role_key=?")
                        .params(
                            bucket,
                            subject,
                            role
                        )
                        .update();
        if (changed == 0) {
            succeed(op);
        } else {
            if (shared && !canShare(
                bucket,
                subject
            )) {
                jdbcClient
                        .sql(
                                """
                                INSERT INTO link_generation VALUES (?,?,1) ON CONFLICT(bucket_id,subject_id)
                                DO UPDATE SET generation=link_generation.generation+1
                                """)
                        .params(
                            bucket,
                            subject
                        )
                        .update();
            }
            Long generation =
                    jdbcClient
                            .sql(
                                    "SELECT generation FROM link_generation WHERE bucket_id=? AND"
                                        + " subject_id=?")
                            .params(
                                bucket,
                                subject
                            )
                            .query(Long.class)
                            .optional()
                            .orElse(0L);
            var event = new HashMap<String, Object>();
            event.put(
                "action",
                "REVOKE"
            );
            event.put(
                "subjectId",
                subject
            );
            event.put(
                "role",
                role
            );
            event.put(
                "generation",
                generation
            );
            permissionEvent(
                bucket,
                op,
                event
            );
        }
        return objectPublications.status(
            owner,
            request
        ).orElseThrow();
    }

    @Override
    public WriteReceipt mode(
        UUID owner,
        UUID bucket,
        String mode,
        UUID request
    ) {
        require(
            owner,
            bucket,
            "BUCKET_ADMIN"
        );
        if (!Set.of(
            "PUBLIC",
            "PRIVATE"
        ).contains(mode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        UUID op = begin(
            owner,
            bucket,
            mode,
            request,
            "MODE",
            null
        );
        if (op != null) {
            int changed =
                    jdbcClient
                            .sql("UPDATE bucket SET read_mode=? WHERE id=? AND read_mode<>?")
                            .params(
                                mode,
                                bucket,
                                mode
                            )
                            .update();
            if (changed == 0) {
                succeed(op);
            } else {
                var event = new HashMap<String, Object>();
                event.put(
                    "action",
                    "MODE"
                );
                event.put(
                    "readMode",
                    mode
                );
                permissionEvent(
                    bucket,
                    op,
                    event
                );
            }
        }
        return objectPublications.status(
            owner,
            request
        ).orElseThrow();
    }

    private void permissionEvent(
        UUID bucket,
        UUID op,
        HashMap<String, Object> event
    ) {
        long revision =
                jdbcClient
                        .sql(
                                "UPDATE bucket SET acl_revision=acl_revision+1 WHERE id=? RETURNING"
                                    + " acl_revision")
                        .param(bucket)
                        .query(Long.class)
                        .single();
        operationBarriers.open(
            op,
            revision
        );
        event.put(
            "barrierId",
            op
        );
        event.put(
            "bucketId",
            bucket
        );
        event.put(
            "revision",
            revision
        );
        catalogOutbox.enqueue(
            "bucket.permissions",
            bucket.toString(),
            event
        );
    }

    private UUID begin(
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
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Different operation parameters"
                );
            }
            return null;
        }
        return op;
    }

    private boolean canShare(
        UUID bucket,
        UUID subject
    ) {
        var roles =
                jdbcClient
                        .sql("SELECT role_key FROM bucket_grant WHERE bucket_id=? AND subject_id=?")
                        .params(
                            bucket,
                            subject
                        )
                        .query(String.class)
                        .list();
        return roles.contains("BUCKET_ADMIN")
                || roles.contains("SHARE")
                        && (roles.contains("READER") || roles.contains("EDITOR"));
    }

    private void require(
        UUID owner,
        UUID bucket,
        String role
    ) {
        if (!jdbcClient
                .sql(
                        """
                        SELECT EXISTS(SELECT 1 FROM bucket_grant WHERE bucket_id=? AND subject_id=? AND role_key IN ('BUCKET_ADMIN',?))
                        """)
                .params(
                    bucket,
                    owner,
                    role
                )
                .query(Boolean.class)
                .single()) {
            throw new AccessDeniedException("Missing bucket permission");
        }
    }

    private void succeed(UUID op) {
        jdbcClient
                .sql("UPDATE catalog_operation SET status='SUCCEEDED' WHERE id=?")
                .param(op)
                .update();
    }
}
