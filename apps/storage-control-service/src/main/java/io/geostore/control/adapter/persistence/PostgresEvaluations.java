package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.Evaluations;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

@Repository
@Transactional
public class PostgresEvaluations implements Evaluations {
    private final JdbcClient jdbcClient;
    private final PolicyInputs policyInputs;
    private final PolicySteps policySteps;
    private final ObjectMapper objectMapper;

    public PostgresEvaluations(
        JdbcClient jdbcClient,
        PolicyInputs policyInputs,
        PolicySteps policySteps,
        ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.policyInputs = policyInputs;
        this.policySteps = policySteps;
        this.objectMapper = objectMapper;
    }

    private PolicyInputs.Context active(UUID jobId) {
        var status =
                jdbcClient
                        .sql("SELECT state FROM evaluation_job WHERE job_id=? FOR UPDATE")
                        .param(jobId)
                        .query(String.class)
                        .optional();
        if (status.isEmpty() || !List.of(
            "QUEUED",
            "RUNNING"
        ).contains(status.get())) {
            return null;
        }
        var context =
                jdbcClient
                        .sql(
                                """
                                SELECT r.id AS "revisionId",c.class_id AS "classId",c.version AS "classVersion",
                                       j.config_version AS "configVersion",h.catalog_revision AS "catalogRevision",
                                       r.source_size AS "sourceBytes",c.min_replicas AS "minReplicas",c.max_replicas AS "maxReplicas",
                                       c.allowed_regions AS "allowedRegions" FROM evaluation_job j JOIN object_revision r ON r.id=j.revision_id
                                JOIN object_head h ON h.current_revision_id=r.id AND h.storage_class_id=j.class_id
                                JOIN storage_class_version c ON c.class_id=j.class_id AND c.version=j.class_version AND c.is_current
                                WHERE j.job_id=? FOR UPDATE OF h
                                """)
                        .param(jobId)
                        .query(PolicyInputs.Context.class)
                        .optional();
        if (context.isEmpty() || context.get().configVersion() != policyInputs.configVersion()) {
            finish(
                jobId,
                "STALE"
            );
            return null;
        }
        return context.get();
    }

    @Override
    public Snapshot snapshot(UUID jobId) {
        var current = active(jobId);
        if (current == null) {
            return null;
        }
        var saved =
                jdbcClient
                        .sql(
                                "SELECT snapshot_id,input::text FROM evaluation_snapshot WHERE"
                                    + " job_id=?")
                        .param(jobId)
                        .query(
                                (row, i) ->
                                        new Snapshot(
                                            row.getObject(
                                                1,
                                                UUID.class
                                            ),
                                            objectMapper.readTree(row.getString(2))
                                        ))
                        .optional();
        if (saved.isPresent()) {
            return saved.get();
        }
        var snapshot =
                new Snapshot(
                    UUID.randomUUID(),
                    objectMapper.valueToTree(policyInputs.load(
                        jobId,
                        current
                    ))
                );
        jdbcClient
                .sql("INSERT INTO evaluation_snapshot VALUES (?,?,?,?::jsonb)")
                .params(
                    jobId,
                    snapshot.snapshotId(),
                    current.catalogRevision(),
                    snapshot.input().toString()
                )
                .update();
        jdbcClient
                .sql("UPDATE evaluation_job SET state='RUNNING' WHERE job_id=?")
                .param(jobId)
                .update();
        return snapshot;
    }

    @Override
    public void accept(
        UUID jobId,
        Result result
    ) {
        var current = active(jobId);
        if (current == null) {
            return;
        }
        var input =
                jdbcClient
                        .sql(
                                """
                                SELECT input::text FROM evaluation_snapshot WHERE job_id=? AND snapshot_id=? AND catalog_revision=?
                                """)
                        .params(
                            jobId,
                            result.snapshotId(),
                            current.catalogRevision()
                        )
                        .query(String.class)
                        .optional();
        if (input.isEmpty() || newerPlanAccepted(jobId)) {
            finish(
                jobId,
                "STALE"
            );
            return;
        }
        if (result.targets() == null || result.remainingDeficit() < 0) {
            throw new IllegalArgumentException("Invalid target count");
        }
        var snapshot = objectMapper.readTree(input.get());
        int eligible = 0;
        for (var target : result.targets()) {
            boolean allowed =
                    snapshot.path("regions")
                            .valueStream()
                            .anyMatch(
                                    r ->
                                            r.path("code").asString().equals(target.region())
                                                    && r.path("allowed").asBoolean());
            boolean profile =
                    snapshot.path("profiles")
                            .valueStream()
                            .anyMatch(p -> p.path("code").asString().equals(target.profile()));
            boolean unchanged =
                    snapshot.path("copies")
                            .valueStream()
                            .anyMatch(
                                    copy ->
                                            copy.path("region").asString().equals(target.region())
                                                    && copy.path("profile")
                                                            .asString()
                                                            .equals(target.profile()));
            if (allowed) {
                eligible++;
            }
            if ((!allowed && !(unchanged && result.remainingDeficit() > 0)) || !profile) {
                throw new IllegalArgumentException("Invalid target or profile");
            }
        }
        if (eligible > current.maxReplicas()
                || Math.max(
                    0,
                    current.minReplicas() - eligible
                ) != result.remainingDeficit()) {
            throw new IllegalArgumentException("Invalid eligible target count");
        }
        UUID plan = UUID.randomUUID();
        jdbcClient
                .sql("INSERT INTO policy_plan VALUES (?,?,?,?::jsonb,?,?,?,?,?)")
                .params(
                    plan,
                    jobId,
                    current.revisionId(),
                    objectMapper.writeValueAsString(result.targets()),
                    result.demandSource(),
                    result.reason(),
                    result.remainingDeficit(),
                    result.cost(),
                    result.remainingDeficit() > 0 ? "DEFICIT" : "ACTIVE"
                )
                .update();
        policySteps.build(
            plan,
            current.revisionId(),
            result.targets(),
            result.remainingDeficit()
        );
        finish(
            jobId,
            result.remainingDeficit() > 0 ? "DEFICIT" : "ACCEPTED"
        );
    }

    private boolean newerPlanAccepted(UUID jobId) {
        return jdbcClient.sql("""
                SELECT EXISTS (
                  SELECT FROM evaluation_job candidate JOIN evaluation_job newer
                    ON newer.revision_id=candidate.revision_id AND newer.evaluation_order>candidate.evaluation_order
                  JOIN policy_plan plan ON plan.job_id=newer.job_id
                  WHERE candidate.job_id=?)
                """).param(jobId).query(Boolean.class).single();
    }

    private void finish(
        UUID jobId,
        String state
    ) {
        jdbcClient
                .sql("UPDATE evaluation_job SET state=?,completed_at=now() WHERE job_id=?")
                .params(
                    state,
                    jobId
                )
                .update();
    }
}
