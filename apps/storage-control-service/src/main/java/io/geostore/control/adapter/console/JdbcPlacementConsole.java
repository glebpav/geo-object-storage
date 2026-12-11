package io.geostore.control.adapter.console;

import io.geostore.control.adapter.scheduling.EvaluationSignals;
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
public class JdbcPlacementConsole implements PlacementConsole {
    private final JdbcClient jdbcClient;
    private final OperationalHistory operationalHistory;
    private final EvaluationSignals evaluationSignals;

    public JdbcPlacementConsole(
        JdbcClient jdbcClient,
        OperationalHistory operationalHistory,
        EvaluationSignals evaluationSignals
    ) {
        this.jdbcClient = jdbcClient;
        this.operationalHistory = operationalHistory;
        this.evaluationSignals = evaluationSignals;
    }

    @Override
    public List<StorageClass> listClasses(UUID actor) {
        boolean allowed =
                jdbcClient
                        .sql(
                                """
                                SELECT EXISTS (SELECT FROM system_grant WHERE subject_id=? AND permission_key='MANAGE_POLICY')
                                    OR EXISTS (SELECT FROM bucket_grant WHERE subject_id=?
                                        AND role_key IN ('BUCKET_ADMIN','OPERATOR','PLAN_VIEWER'))
                                """)
                        .params(
                            actor,
                            actor
                        )
                        .query(Boolean.class)
                        .single();
        if (!allowed) throw new AccessDeniedException("Class access required");
        return jdbcClient
                .sql(
                        """
                        SELECT c.class_id AS id,c.name,v.version,v.min_replicas,v.max_replicas,v.allowed_regions
                        FROM storage_class c JOIN storage_class_version v USING(class_id)
                        WHERE v.is_current ORDER BY c.name,c.class_id
                        """)
                .query(StorageClass.class)
                .list();
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Placement read(
        UUID actor,
        UUID bucket,
        String key
    ) {
        boolean canAssign = permission(
            actor,
            bucket,
            false
        );
        record Head(UUID revisionId, UUID classId, int minReplicas) {}
        Head head =
                jdbcClient
                        .sql(
                                """
                                SELECT h.current_revision_id AS revision_id,h.storage_class_id AS class_id,c.min_replicas
                                FROM object_head h JOIN storage_class_version c ON c.class_id=h.storage_class_id AND c.is_current
                                WHERE h.bucket_id=? AND h.object_key=? AND h.current_revision_id IS NOT NULL
                                """)
                        .params(
                            bucket,
                            key
                        )
                        .query(Head.class)
                        .optional()
                        .orElseThrow(Missing::new);
        List<Replica> replicas =
                jdbcClient
                        .sql(
                                """
                                SELECT region_id,profile FROM object_representation
                                WHERE revision_id=? AND state='READY' ORDER BY region_id
                                """)
                        .param(head.revisionId())
                        .query(Replica.class)
                        .list();
        List<String> targetRegions =
                jdbcClient
                        .sql(
                                """
                                SELECT DISTINCT target->>'region' FROM (
                                    SELECT p.targets FROM policy_plan p JOIN evaluation_job j ON j.job_id=p.job_id
                                    WHERE p.revision_id=? AND j.class_id=? AND p.state<>'SUPERSEDED'
                                    ORDER BY j.requested_at DESC,j.job_id DESC LIMIT 1
                                ) chosen CROSS JOIN LATERAL jsonb_array_elements(chosen.targets) AS target ORDER BY 1
                                """)
                        .params(
                            head.revisionId(),
                            head.classId()
                        )
                        .query(String.class)
                        .list();
        List<Job> jobs =
                jdbcClient
                        .sql(
                                """
                                SELECT j.job_id,j.cause AS reason,COALESCE(p.state,j.state) AS status,j.config_version,
                                       p.demand_source,j.job_id AS operation_id
                                FROM evaluation_job j LEFT JOIN policy_plan p ON p.job_id=j.job_id
                                WHERE j.revision_id=? ORDER BY j.requested_at DESC,j.job_id DESC LIMIT 100
                                """)
                        .param(head.revisionId())
                        .query(Job.class)
                        .list();
        return new Placement(
            head.revisionId(),
            head.classId(),
            head.minReplicas(),
            canAssign,
            replicas,
            targetRegions,
            jobs
        );
    }

    @Override
    @Transactional
    public void assign(
        UUID actor,
        UUID bucket,
        String key,
        UUID expectedRevision,
        UUID classId
    ) {
        if (expectedRevision == null || classId == null)
            throw new IllegalArgumentException("Revision and class required");
        permission(
            actor,
            bucket,
            true
        );
        record Head(UUID revisionId, UUID classId) {}
        var head =
                jdbcClient
                        .sql(
                                """
                                SELECT current_revision_id AS revision_id,storage_class_id AS class_id FROM object_head
                                WHERE bucket_id=? AND object_key=? FOR UPDATE
                                """)
                        .params(
                            bucket,
                            key
                        )
                        .query(Head.class)
                        .optional()
                        .orElseThrow(Missing::new);
        if (head.revisionId() == null) throw new Missing();
        if (!head.revisionId().equals(expectedRevision)) throw new Conflict();
        if (head.classId().equals(classId)) return;
        jdbcClient
                .sql(
                        """
                        SELECT version FROM storage_class_version WHERE class_id=? AND is_current FOR SHARE
                        """)
                .param(classId)
                .query(Long.class)
                .optional()
                .orElseThrow(Missing::new);
        jdbcClient
                .sql("UPDATE object_head SET storage_class_id=? WHERE bucket_id=? AND object_key=?")
                .params(
                    classId,
                    bucket,
                    key
                )
                .update();
        evaluationSignals.changedRevision(
            head.revisionId(),
            UUID.randomUUID()
        );
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Operation operation(
        UUID actor,
        UUID id
    ) {
        record Owner(
                UUID bucketId,
                UUID jobId,
                UUID planId,
                String cause,
                String state,
                UUID initiator,
                boolean ownManualResult
        ) {}
        var owner =
                jdbcClient
                        .sql(
                                """
                                SELECT r.bucket_id,j.job_id,p.id AS plan_id,j.cause,COALESCE(p.state,j.state) AS state,
                                    m.actor_id AS initiator, EXISTS (
                                        SELECT FROM system_grant g WHERE g.subject_id=? AND g.subject_id=m.actor_id
                                        AND g.permission_key='MANAGE_POLICY'
                                    ) AS own_manual_result
                                FROM evaluation_job j JOIN object_revision r ON r.id=j.revision_id
                                LEFT JOIN policy_plan p ON p.job_id=j.job_id
                                LEFT JOIN evaluation_signal s ON s.signal_id=j.job_id
                                LEFT JOIN evaluation_scan m ON m.request_id=s.scan_request_id
                                WHERE j.job_id=? OR p.id=? OR EXISTS (SELECT FROM policy_step s WHERE s.plan_id=p.id AND s.id=?)
                                """)
                        .params(
                            actor,
                            id,
                            id,
                            id
                        )
                        .query(Owner.class)
                        .optional()
                        .orElse(null);
        if (owner == null) return operationalHistory.catalogOperation(
            actor,
            id
        );
        if (!owner.ownManualResult()) {
            permission(
                actor,
                owner.bucketId(),
                false
            );
        }
        var steps =
                jdbcClient
                        .sql(
                                """
                                SELECT id,target_region AS region_id,state AS status,kind FROM policy_step
                                WHERE plan_id=? ORDER BY target_region,id
                                """)
                        .param(owner.planId())
                        .query(Step.class)
                        .list();
        return new Operation(
            id,
            owner.state(),
            owner.initiator() == null ? null : owner.initiator().toString(),
            owner.cause(),
            steps,
            List.of()
        );
    }

    private boolean permission(
        UUID actor,
        UUID bucket,
        boolean requireWrite
    ) {
        var roles =
                jdbcClient
                        .sql(
                                """
                                SELECT role_key FROM bucket_grant WHERE bucket_id=? AND subject_id=?
                                    AND role_key IN ('BUCKET_ADMIN','PLAN_VIEWER','OPERATOR')
                                """)
                        .params(
                            bucket,
                            actor
                        )
                        .query(String.class)
                        .list();
        boolean write = roles.contains("BUCKET_ADMIN") || roles.contains("OPERATOR");
        if (roles.isEmpty() || requireWrite && !write)
            throw new AccessDeniedException("Placement access required");
        return write;
    }
}
