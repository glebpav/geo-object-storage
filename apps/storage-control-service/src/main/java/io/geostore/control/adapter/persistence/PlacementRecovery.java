package io.geostore.control.adapter.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
public class PlacementRecovery {
    record Plan(UUID id, UUID revision) {}

    private final JdbcClient jdbcClient;
    private final PolicySteps policySteps;

    public PlacementRecovery(
        JdbcClient jdbcClient,
        PolicySteps policySteps
    ) {
        this.jdbcClient = jdbcClient;
        this.policySteps = policySteps;
    }

    @Scheduled(fixedDelayString = "${placement.recovery-interval-ms:10000}")
    @Transactional
    public void recover() {
        var plans =
                jdbcClient
                        .sql(
                                """
                                SELECT p.id,p.revision_id AS revision FROM policy_plan p WHERE EXISTS (
                                    SELECT 1 FROM policy_step s WHERE s.plan_id=p.id AND (
                                      (s.state='RUNNING' AND NOT EXISTS (
                                        SELECT FROM placement_attempt a WHERE a.step_id=s.id AND a.lease_until>now()))
                                      OR (s.state='READY' AND (s.last_sent_at IS NULL OR s.last_sent_at<now()-interval '1 minute'))
                                      OR (s.state='WAITING' AND s.kind='RETIRE' AND EXISTS (
                                        SELECT 1 FROM cleanup_revision c WHERE c.revision_id=p.revision_id))))
                                ORDER BY p.id LIMIT 64 FOR UPDATE SKIP LOCKED
                                """)
                        .query(Plan.class)
                        .list();
        for (var plan : plans) {
            jdbcClient.sql("""
                    UPDATE policy_step s SET state='READY' WHERE plan_id=? AND state='RUNNING'
                    AND NOT EXISTS (SELECT FROM placement_attempt a WHERE a.step_id=s.id AND a.lease_until>now())
                    """).param(plan.id()).update();
            policySteps.dispatch(
                plan.id(),
                plan.revision()
            );
        }
    }
}
