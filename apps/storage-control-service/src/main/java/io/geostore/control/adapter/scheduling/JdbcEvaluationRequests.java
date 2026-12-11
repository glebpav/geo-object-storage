package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.EvaluationRequests;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcEvaluationRequests implements EvaluationRequests {
    private static final int PAGE_SIZE = 50;
    private final JdbcClient jdbcClient;

    private final EvaluationSignals evaluationSignals;

    JdbcEvaluationRequests(
        JdbcClient jdbcClient,
        EvaluationSignals evaluationSignals
    ) {
        this.jdbcClient = jdbcClient;
        this.evaluationSignals = evaluationSignals;
    }

    @Override
    public void submit(
        UUID actor,
        UUID requestId,
        Map<String, ?> scope
    ) {
        evaluationSignals.scan(
            requestId,
            actor,
            scope,
            "MANUAL",
            Instant.now(),
            evaluationSignals.version()
        );
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<Page> find(
        UUID actor,
        UUID requestId,
        UUID after
    ) {
        var status = jdbcClient.sql("""
                SELECT CASE WHEN complete THEN 'SCANNED' ELSE 'PENDING' END
                FROM evaluation_scan WHERE request_id=? AND actor_id=? AND kind='MANUAL'
                """).params(
                    requestId,
                    actor
                ).query(String.class).optional();
        if (status.isEmpty()) return Optional.empty();
        var outcomes = jdbcClient.sql("""
                SELECT s.revision_id, coalesce(p.state,j.state,s.status) AS status, j.job_id
                FROM evaluation_signal s LEFT JOIN evaluation_job j ON j.job_id=s.signal_id
                LEFT JOIN policy_plan p ON p.job_id=j.job_id
                WHERE s.scan_request_id=:id AND (:after::uuid IS NULL OR s.revision_id>:after)
                ORDER BY s.revision_id LIMIT :limit
                """).param(
                    "id",
                    requestId
                ).param(
                    "after",
                    after,
                    Types.OTHER
                ).param(
                    "limit",
                    PAGE_SIZE + 1
                ).query(Outcome.class).list();
        var more = outcomes.size() > PAGE_SIZE;
        var page = more ? outcomes.subList(
            0,
            PAGE_SIZE
        ) : outcomes;
        return Optional.of(new Page(
            requestId,
            status.get(),
            page,
            more ? page.getLast().revisionId() : null
        ));
    }
}
