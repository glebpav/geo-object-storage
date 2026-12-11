package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.ObjectPublications;
import io.geostore.control.domain.model.FirstCopy;
import io.geostore.control.domain.model.WriteReceipt;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PostgresPublications implements ObjectPublications {
    private static final UUID STANDARD = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final String RECEIPT =
            """
            SELECT client_operation_id AS "operationId", result_revision_id AS "revisionId", status,
                   actual_revision_id AS "actualRevision", expected_revision_id AS "expectedRevision",
                   representation_id AS "representationId" FROM catalog_operation
            WHERE owner_id=? AND client_operation_id=?
            """;
    private final JdbcClient jdbcClient;
    private final OperationBarriers operationBarriers;
    private final PolicyInputs policyInputs;
    private final CatalogRoutes catalogRoutes;
    private final CatalogOutbox catalogOutbox;

    public PostgresPublications(
        JdbcClient jdbcClient,
        OperationBarriers operationBarriers,
        PolicyInputs policyInputs,
        CatalogRoutes catalogRoutes,
        CatalogOutbox catalogOutbox
    ) {
        this.jdbcClient = jdbcClient;
        this.operationBarriers = operationBarriers;
        this.policyInputs = policyInputs;
        this.catalogRoutes = catalogRoutes;
        this.catalogOutbox = catalogOutbox;
    }

    @Override
    @Transactional
    public WriteReceipt register(
        String region,
        FirstCopy copy
    ) {
        String kind = copy.expectedRevision() == null ? "CREATE" : "REPLACE";
        UUID internalId = UUID.randomUUID();
        int inserted =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO catalog_operation(id,client_operation_id,owner_id,bucket_id,object_key,kind,
                                                              expected_revision_id,status,content_fingerprint,created_at)
                                VALUES (?,?,?,?,?,?,?,'NEW',?,now()) ON CONFLICT(owner_id,client_operation_id) DO NOTHING
                                """)
                        .params(
                            internalId,
                            copy.operationId(),
                            copy.ownerId(),
                            copy.bucketId(),
                            copy.key(),
                            kind,
                            copy.expectedRevision(),
                            fingerprint(copy)
                        )
                        .update();
        if (inserted == 0) {
            boolean same =
                    jdbcClient
                            .sql(
                                    """
                                    SELECT bucket_id=? AND object_key=? AND kind=? AND expected_revision_id IS NOT DISTINCT FROM ?
                                           AND content_fingerprint=? FROM catalog_operation WHERE owner_id=? AND client_operation_id=?
                                    """)
                            .params(
                                copy.bucketId(),
                                copy.key(),
                                kind,
                                copy.expectedRevision(),
                                fingerprint(copy),
                                copy.ownerId(),
                                copy.operationId()
                            )
                            .query(Boolean.class)
                            .single();
            if (!same) {
                return new WriteReceipt(
                    copy.operationId(),
                    null,
                    "CONFLICT",
                    null,
                    copy.expectedRevision(),
                    null
                );
            }
            return status(
                copy.ownerId(),
                copy.operationId()
            ).orElseThrow();
        }
        boolean serving =
                jdbcClient
                        .sql("SELECT state='SERVING' FROM region WHERE id=? FOR SHARE")
                        .param(region)
                        .query(Boolean.class)
                        .optional()
                        .orElse(false);
        if (!serving) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "Region admission pending"
            );
        }
        jdbcClient
                .sql(
                        """
                        INSERT INTO object_head(bucket_id,object_key,catalog_revision,storage_class_id)
                        VALUES (?,?,0,?) ON CONFLICT DO NOTHING
                        """)
                .params(
                    copy.bucketId(),
                    copy.key(),
                    STANDARD
                )
                .update();
        record Head(UUID current, UUID storageClass) {}
        Head head =
                jdbcClient
                        .sql(
                                """
                                SELECT current_revision_id AS current,storage_class_id AS "storageClass" FROM object_head
                                WHERE bucket_id=? AND object_key=? FOR UPDATE
                                """)
                        .params(
                            copy.bucketId(),
                            copy.key()
                        )
                        .query(Head.class)
                        .single();
        if (!java.util.Objects.equals(
            head.current(),
            copy.expectedRevision()
        )) {
            jdbcClient
                    .sql(
                            "UPDATE catalog_operation SET status='CONFLICT',actual_revision_id=?"
                                + " WHERE id=?")
                    .params(
                        head.current(),
                        internalId
                    )
                    .update();
            return status(
                copy.ownerId(),
                copy.operationId()
            ).orElseThrow();
        }
        UUID revision = UUID.randomUUID();
        jdbcClient
                .sql(
                        """
                        INSERT INTO object_revision VALUES (?,?,?,?,?,?,now())
                        """)
                .params(
                    revision,
                    copy.bucketId(),
                    copy.key(),
                    copy.sourceSize(),
                    copy.contentType(),
                    copy.checksum()
                )
                .update();
        jdbcClient
                .sql(
                        """
                        INSERT INTO object_representation VALUES (?,?,?,?,?,?,?,'READY')
                        """)
                .params(
                    copy.representationId(),
                    revision,
                    region,
                    copy.physicalKey(),
                    copy.profile(),
                    copy.encodedLength(),
                    copy.encodedChecksum()
                )
                .update();
        jdbcClient
                .sql(
                        """
                        UPDATE object_head SET current_revision_id=?,catalog_revision=catalog_revision+1
                        WHERE bucket_id=? AND object_key=?
                        """)
                .params(
                    revision,
                    copy.bucketId(),
                    copy.key()
                )
                .update();
        jdbcClient
                .sql(
                        """
                        UPDATE catalog_operation SET status='SUCCEEDED',result_revision_id=?,representation_id=? WHERE id=?
                        """)
                .params(
                    revision,
                    copy.representationId(),
                    internalId
                )
                .update();
        UUID jobId = UUID.randomUUID();
        long configVersion = policyInputs.configVersion();
        int queued =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO evaluation_job(job_id,revision_id,class_id,class_version,config_version,cause,state,requested_at)
                                SELECT ?,?,?,version,?,'FIRST_PUBLICATION','QUEUED',now() FROM storage_class_version
                                WHERE class_id=? AND is_current
                                """)
                        .params(
                            jobId,
                            revision,
                            head.storageClass(),
                            configVersion,
                            head.storageClass()
                        )
                        .update();
        if (queued != 1) {
            throw new IllegalStateException("No active storage class version");
        }
        var route =
                catalogRoutes.read(
                    copy.bucketId(),
                    copy.key(),
                    head.current() == null ? null : internalId
                );
        if (head.current() != null) {
            jdbcClient
                    .sql("UPDATE catalog_operation SET actual_revision_id=? WHERE id=?")
                    .params(
                        head.current(),
                        internalId
                    )
                    .update();
            operationBarriers.open(
                internalId,
                route.catalogRevision()
            );
        }
        catalogOutbox.enqueue(
            "catalog.events",
            copy.bucketId() + "/" + copy.key(),
            route
        );
        catalogOutbox.enqueue(
            "model.jobs",
            jobId.toString(),
            Map.of(
                "jobId",
                jobId,
                "revisionId",
                revision,
                "bucketId",
                copy.bucketId(),
                "key",
                copy.key(),
                "configVersion",
                configVersion,
                "cause",
                "FIRST_PUBLICATION"
            )
        );
        return status(
            copy.ownerId(),
            copy.operationId()
        ).orElseThrow();
    }

    @Override
    public Optional<WriteReceipt> status(
        UUID ownerId,
        UUID operationId
    ) {
        return jdbcClient
                .sql(RECEIPT)
                .params(
                    ownerId,
                    operationId
                )
                .query(WriteReceipt.class)
                .optional();
    }

    private String fingerprint(FirstCopy copy) {
        return copy.sourceSize() + ":" + copy.checksum() + ":" + copy.contentType();
    }
}
