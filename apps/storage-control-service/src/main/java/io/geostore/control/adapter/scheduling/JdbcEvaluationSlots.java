package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.EvaluationSlots;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
class JdbcEvaluationSlots implements EvaluationSlots {
    private final JdbcClient jdbcClient;

    JdbcEvaluationSlots(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    @Transactional
    public void claim(
        UUID claimId,
        UUID jobId
    ) {
        // A delayed message for closed or nonexistent work is acknowledged by the normal input GET.
        if (!jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT FROM evaluation_job WHERE job_id=? AND state IN"
                            + " ('QUEUED','RUNNING'))")
                .param(jobId)
                .query(Boolean.class)
                .single()) return;
        jdbcClient.sql("SELECT pg_advisory_xact_lock(76001131)").query((rs, n) -> true).single();
        jdbcClient.sql("DELETE FROM evaluation_slot WHERE lease_until<=clock_timestamp()").update();
        if (jdbcClient
                        .sql(
                                """
                                UPDATE evaluation_slot SET lease_until=clock_timestamp()+interval '90 seconds'
                                WHERE claim_id=? AND job_id=?
                                """)
                        .params(
                            claimId,
                            jobId
                        )
                        .update()
                != 0) return;
        int inserted =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO evaluation_slot(claim_id,job_id,lease_until)
                                SELECT ?,?,clock_timestamp()+interval '90 seconds'
                                WHERE (SELECT count(*) FROM evaluation_slot) < (SELECT (settings->>'maxConcurrent')::int
                                    FROM scheduler_config ORDER BY version DESC LIMIT 1) ON CONFLICT DO NOTHING
                                """)
                        .params(
                            claimId,
                            jobId
                        )
                        .update();
        if (inserted == 0)
            throw new Occupied();
    }

    @Override
    public void release(UUID claimId) {
        jdbcClient.sql("DELETE FROM evaluation_slot WHERE claim_id=?").param(claimId).update();
    }
}
