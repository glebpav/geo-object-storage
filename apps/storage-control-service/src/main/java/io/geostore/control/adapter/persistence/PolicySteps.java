package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.Evaluations;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
public class PolicySteps {
    private final JdbcClient jdbcClient;
    private final CatalogOutbox catalogOutbox;

    record Ready(UUID id, String region, String profile) {}

    public PolicySteps(
        JdbcClient jdbcClient,
        CatalogOutbox catalogOutbox
    ) {
        this.jdbcClient = jdbcClient;
        this.catalogOutbox = catalogOutbox;
    }

    void build(
        UUID planId,
        UUID revisionId,
        List<Evaluations.Target> targets,
        int deficit
    ) {
        jdbcClient.sql("""
                UPDATE policy_plan SET state='SUPERSEDED'
                WHERE revision_id=? AND id<>? AND state IN ('ACTIVE','RUNNING','DEFICIT')
                """).params(
                    revisionId,
                    planId
                ).update();
        var ready =
                jdbcClient
                        .sql(
                                """
                                SELECT id,region_id AS region,profile FROM object_representation
                                WHERE revision_id=? AND state='READY'
                                """)
                        .param(revisionId)
                        .query(Ready.class)
                        .list();
        var keep = targets.stream().map(Evaluations.Target::region).collect(Collectors.toSet());
        if (keep.size() != targets.size()) {
            throw new IllegalArgumentException("Duplicate target");
        }
        for (var target : targets) {
            var local = ready.stream().filter(r -> r.region().equals(target.region())).findFirst();
            if (local.isPresent() && local.get().profile().equals(target.profile())) {
                continue;
            }
            if (ready.stream().noneMatch(r -> r.id().equals(target.sourceRepresentationId()))) {
                throw new IllegalArgumentException("Source is not ready");
            }
            String kind = local.isPresent() ? "RECOMPRESS" : "COPY";
            if (adoptTransfer(
                planId,
                revisionId,
                kind,
                target
            )) {
                continue;
            }
            add(
                planId,
                kind,
                target.region(),
                target.sourceRepresentationId(),
                target.profile(),
                "READY"
            );
        }
        if (deficit == 0 && !keep.isEmpty()) {
            for (var copy : ready) {
                if (!keep.contains(copy.region())) {
                    add(
                        planId,
                        "RETIRE",
                        copy.region(),
                        copy.id(),
                        copy.profile(),
                        "WAITING"
                    );
                }
            }
        }
        jdbcClient.sql("""
                UPDATE policy_step s SET state=t.next_state FROM superseded_step_transition t
                WHERE s.id=t.id AND t.revision_id=? AND t.state<>t.next_state
                """).param(revisionId).update();
        dispatch(
            planId,
            revisionId
        );
    }

    private boolean adoptTransfer(
        UUID planId,
        UUID revisionId,
        String kind,
        Evaluations.Target target
    ) {
        return jdbcClient.sql("""
                UPDATE policy_step SET plan_id=? WHERE id=(
                  SELECT s.id FROM policy_step s JOIN policy_plan old ON old.id=s.plan_id
                  JOIN object_representation src ON src.id=s.source_representation_id
                  WHERE old.revision_id=? AND old.state='SUPERSEDED' AND src.state='READY'
                    AND s.target_region=? AND s.target_profile=? AND s.kind=? AND s.state IN ('RUNNING','READY')
                  ORDER BY (s.state='RUNNING') DESC,s.id LIMIT 1 FOR UPDATE OF s)
                """).params(
                    planId,
                    revisionId,
                    target.region(),
                    target.profile(),
                    kind
                ).update() == 1;
    }

    public void dispatch(
        UUID planId,
        UUID revisionId
    ) {
        jdbcClient
                .sql(
                        """
                        UPDATE policy_step SET state='READY'
                        WHERE plan_id=? AND state='WAITING' AND (
                          NOT EXISTS (SELECT 1 FROM policy_step WHERE plan_id=? AND kind<>'RETIRE' AND state<>'DONE')
                          OR (kind='RETIRE' AND EXISTS (SELECT 1 FROM cleanup_revision WHERE revision_id=?)))
                        """)
                .params(
                    planId,
                    planId,
                    revisionId
                )
                .update();
        record Step(UUID id, String kind, String region) {}
        var steps =
                jdbcClient
                        .sql(
                                """
                                SELECT id,kind,target_region AS region FROM policy_step WHERE plan_id=? AND state='READY'
                                  AND (last_sent_at IS NULL OR last_sent_at < now()-interval '1 minute') FOR UPDATE
                                """)
                        .param(planId)
                        .query(Step.class)
                        .list();
        for (var step : steps) {
            catalogOutbox.enqueue(
                "storage.commands." + step.region(),
                step.id().toString(),
                Map.of(
                    "stepId",
                    step.id(),
                    "planId",
                    planId,
                    "revisionId",
                    revisionId,
                    "kind",
                    step.kind(),
                    "targetRegion",
                    step.region()
                )
            );
            jdbcClient
                    .sql("UPDATE policy_step SET last_sent_at=now() WHERE id=?")
                    .param(step.id())
                    .update();
        }
        jdbcClient
                .sql(
                        """
                        UPDATE policy_plan p SET state='DONE' WHERE id=? AND state<>'SUPERSEDED' AND (
                          (remaining_deficit=0 AND NOT EXISTS (
                            SELECT 1 FROM policy_step s WHERE s.plan_id=p.id AND s.state<>'DONE'))
                          OR (EXISTS (SELECT 1 FROM cleanup_revision c WHERE c.revision_id=p.revision_id)
                              AND NOT EXISTS (SELECT 1 FROM policy_step s WHERE s.plan_id=p.id
                                              AND s.state NOT IN ('DONE','CANCELLED'))))
                        """)
                .param(planId)
                .update();
    }

    private void add(
        UUID plan,
        String kind,
        String region,
        UUID source,
        String profile,
        String state
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO policy_step(id,plan_id,kind,target_region,source_representation_id,target_profile,state)
                        VALUES (?,?,?,?,?,?,?)
                        """)
                .params(
                    UUID.randomUUID(),
                    plan,
                    kind,
                    region,
                    source,
                    profile,
                    state
                )
                .update();
    }
}
