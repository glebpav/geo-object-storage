package io.geostore.control.adapter.consoleadmin;

import io.geostore.control.application.boundary.console.PlacementConsole;
import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
public class JdbcOperationalHistory implements OperationalHistory {
    private final JdbcClient jdbcClient;

    public JdbcOperationalHistory(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public String mode(
        UUID actor,
        UUID bucket
    ) {
        return jdbcClient
                .sql(
                        "SELECT b.read_mode FROM bucket b WHERE b.id=? AND EXISTS(SELECT FROM"
                            + " bucket_grant g WHERE g.bucket_id=b.id AND g.subject_id=?)")
                .params(
                    bucket,
                    actor
                )
                .query(String.class)
                .optional()
                .orElseThrow(() -> new AccessDeniedException("Bucket role required"));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Grant> grants(
        UUID actor,
        UUID bucket
    ) {
        if (!jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT 1 FROM bucket_grant WHERE bucket_id=? AND"
                                + " subject_id=? AND role_key='BUCKET_ADMIN')")
                .params(
                    bucket,
                    actor
                )
                .query(Boolean.class)
                .single()) throw new AccessDeniedException("Bucket administration required");
        return jdbcClient
                .sql(
                        "SELECT subject_id,role_key AS role FROM bucket_grant WHERE bucket_id=?"
                                + " ORDER BY subject_id,role_key")
                .param(bucket)
                .query(Grant.class)
                .list();
    }

    @Override
    public List<Entry> search(
        UUID actor,
        UUID bucket,
        String key,
        String region
    ) {
        return jdbcClient
                .sql(
                        """
                        WITH scopes AS (SELECT bucket_id FROM bucket_grant WHERE subject_id=:actor
                            AND role_key IN ('BUCKET_ADMIN','OPERATOR','PLAN_VIEWER')),
                        operations AS (
                          SELECT o.client_operation_id AS id,o.status,o.kind AS reason,o.created_at AS at
                          FROM catalog_operation o WHERE (o.owner_id=:actor OR o.bucket_id IN (SELECT bucket_id FROM scopes))
                          AND (:bucket::uuid IS NULL OR o.bucket_id=:bucket) AND (:key::text IS NULL OR o.object_key=:key)
                          AND (:region::text IS NULL OR EXISTS(SELECT FROM barrier_region b WHERE b.barrier_id=coalesce(o.follows_barrier_id,o.id)
                              AND b.region_id=:region)
                              OR EXISTS(SELECT FROM object_representation r WHERE r.id=o.representation_id AND r.region_id=:region))
                          UNION ALL
                          SELECT j.job_id,COALESCE(p.state,j.state),j.cause,j.requested_at
                          FROM evaluation_job j JOIN object_revision r ON r.id=j.revision_id LEFT JOIN policy_plan p ON p.job_id=j.job_id
                          WHERE r.bucket_id IN (SELECT bucket_id FROM scopes) AND (:bucket::uuid IS NULL OR r.bucket_id=:bucket)
                            AND (:key::text IS NULL OR r.object_key=:key) AND (:region::text IS NULL OR EXISTS (
                              SELECT FROM policy_step s WHERE s.plan_id=p.id AND s.target_region=:region)))
                        SELECT id,status,reason FROM operations ORDER BY at DESC,id DESC LIMIT 100
                        """)
                .param(
                    "actor",
                    actor
                )
                .param(
                    "bucket",
                    bucket,
                    java.sql.Types.OTHER
                )
                .param(
                    "key",
                    key,
                    java.sql.Types.VARCHAR
                )
                .param(
                    "region",
                    region,
                    java.sql.Types.VARCHAR
                )
                .query(Entry.class)
                .list();
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PlacementConsole.Operation catalogOperation(
        UUID actor,
        UUID operation
    ) {
        record Item(UUID internalId, String status, String reason, UUID ownerId) {}
        var matches =
                jdbcClient
                        .sql(
                                """
                                SELECT coalesce(o.follows_barrier_id,o.id) AS internal_id,o.status,o.kind AS reason,o.owner_id
                                FROM catalog_operation o WHERE o.client_operation_id=? AND (o.owner_id=? OR EXISTS(
                                  SELECT FROM bucket_grant g WHERE g.bucket_id=o.bucket_id AND g.subject_id=?
                                    AND g.role_key IN ('BUCKET_ADMIN','OPERATOR','PLAN_VIEWER')))
                                ORDER BY (o.owner_id=?) DESC,o.created_at DESC LIMIT 2
                                """)
                        .params(
                            operation,
                            actor,
                            actor,
                            actor
                        )
                        .query(Item.class)
                        .list();
        if (matches.isEmpty()) throw new PlacementConsole.Missing();
        var item = matches.getFirst();
        if (matches.size() > 1 && !item.ownerId().equals(actor))
            throw new PlacementConsole.Conflict();
        var regions =
                jdbcClient
                        .sql(
                                """
                                SELECT region_id,acknowledged_at IS NOT NULL AS done FROM barrier_region
                                WHERE barrier_id=? ORDER BY region_id
                                """)
                        .param(item.internalId())
                        .query((rs, n) -> new Region(
                            rs.getString(1),
                            rs.getBoolean(2)
                        ))
                        .list();
        var steps =
                regions.stream()
                        .map(
                                r ->
                                        new PlacementConsole.Step(
                                            UUID.nameUUIDFromBytes(
                                                        (item.internalId() + "/" + r.id())
                                                                .getBytes(
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8)),
                                            r.id(),
                                            r.done() ? "DONE" : "WAITING",
                                            "ACKNOWLEDGE"
                                        ))
                        .toList();
        return new PlacementConsole.Operation(
            operation,
            item.status(),
            item.ownerId().toString(),
            item.reason(),
            steps,
            regions.stream().filter(r -> !r.done()).map(Region::id).toList()
        );
    }

    private record Region(String id, boolean done) {}
}
