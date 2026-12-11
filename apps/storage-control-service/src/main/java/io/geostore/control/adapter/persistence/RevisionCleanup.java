package io.geostore.control.adapter.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
public class RevisionCleanup {
    private final JdbcClient jdbcClient;
    private final PolicySteps policySteps;

    public RevisionCleanup(
        JdbcClient jdbcClient,
        PolicySteps policySteps
    ) {
        this.jdbcClient = jdbcClient;
        this.policySteps = policySteps;
    }

    @Scheduled(fixedDelayString = "${lifecycle.cleanup-delay-ms:5000}")
    @Transactional
    public void schedule() {
        record Closed(UUID operation, UUID revision) {}
        var batch =
                jdbcClient
                        .sql(
                                """
                                SELECT o.id AS operation,o.actual_revision_id AS revision FROM catalog_operation o
                                WHERE o.kind IN ('REPLACE','DELETE') AND o.status='SUCCEEDED' AND o.actual_revision_id IS NOT NULL
                                  AND NOT EXISTS(SELECT 1 FROM cleanup_revision x WHERE x.operation_id=o.id)
                                ORDER BY o.created_at LIMIT 32 FOR UPDATE SKIP LOCKED
                                """)
                        .query(Closed.class)
                        .list();
        for (var closed : batch) {
            UUID job =
                    jdbcClient
                            .sql(
                                    """
                                    SELECT job_id FROM evaluation_job WHERE revision_id=? ORDER BY requested_at LIMIT 1 FOR UPDATE
                                    """)
                            .param(closed.revision())
                            .query(UUID.class)
                            .single();
            UUID plan =
                    jdbcClient
                            .sql(
                                    """
                                    INSERT INTO policy_plan VALUES (?,?,?,'[]','UNKNOWN','CLOSED_REVISION',0,NULL,'ACTIVE')
                                    ON CONFLICT(job_id) DO UPDATE SET state='ACTIVE' RETURNING id
                                    """)
                            .params(
                                UUID.randomUUID(),
                                job,
                                closed.revision()
                            )
                            .query(UUID.class)
                            .single();
            jdbcClient
                    .sql(
                            """
                            UPDATE policy_step SET state='CANCELLED' WHERE plan_id IN (SELECT id FROM policy_plan WHERE revision_id=?)
                            AND kind<>'RETIRE' AND state NOT IN ('DONE','CANCELLED')
                            """)
                    .param(closed.revision())
                    .update();
            jdbcClient
                    .sql(
                            """
                            INSERT INTO policy_step(id,plan_id,kind,target_region,source_representation_id,target_profile,state)
                            SELECT gen_random_uuid(),?,'RETIRE',r.region_id,r.id,r.profile,'READY' FROM object_representation r
                            WHERE revision_id=? AND state IN ('READY','SUPERSEDED','RETIRING')
                            AND NOT EXISTS(SELECT 1 FROM policy_step s WHERE s.source_representation_id=r.id
                                           AND s.kind='RETIRE' AND s.state<>'CANCELLED')
                            """)
                    .params(
                        plan,
                        closed.revision()
                    )
                    .update();
            jdbcClient
                    .sql("INSERT INTO cleanup_revision VALUES (?,?)")
                    .params(
                        closed.operation(),
                        closed.revision()
                    )
                    .update();
            policySteps.dispatch(
                plan,
                closed.revision()
            );
        }
    }
}
