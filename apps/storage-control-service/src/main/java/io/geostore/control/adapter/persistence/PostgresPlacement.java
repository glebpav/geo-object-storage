package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.Placement;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@Repository
@Transactional
public class PostgresPlacement implements Placement {
    private final JdbcClient jdbcClient;
    private final CatalogRoutes catalogRoutes;
    private final CatalogOutbox catalogOutbox;
    private final PolicySteps policySteps;

    public PostgresPlacement(
        JdbcClient jdbcClient,
        CatalogRoutes catalogRoutes,
        CatalogOutbox catalogOutbox,
        PolicySteps policySteps
    ) {
        this.jdbcClient = jdbcClient;
        this.catalogRoutes = catalogRoutes;
        this.catalogOutbox = catalogOutbox;
        this.policySteps = policySteps;
    }

    private record Step(
            UUID id,
            UUID planId,
            UUID revisionId,
            UUID bucketId,
            String key,
            String kind,
            String target,
            UUID sourceId,
            String sourceRegion,
            String sourceKey,
            String sourceProfile,
            String targetProfile,
            long sourceSize,
            String checksum,
            String state,
            UUID current,
            boolean validClass) {}

    private record Lease(
            long number,
            UUID instance,
            UUID representation,
            String physicalKey,
            boolean live,
            boolean completed) {}

    private Step lock(
        Worker worker,
        UUID id
    ) {
        // Plan acceptance can reassign a live step. Acquire the immutable object's lock
        // first, then read the step and its current plan in a fresh statement.
        jdbcClient.sql("""
                SELECT h.bucket_id FROM policy_step s JOIN object_representation src ON src.id=s.source_representation_id
                JOIN object_revision r ON r.id=src.revision_id
                JOIN object_head h ON h.bucket_id=r.bucket_id AND h.object_key=r.object_key
                WHERE s.id=? FOR UPDATE OF h
                """).param(id).query(UUID.class).optional();
        var step =
                jdbcClient
                        .sql(
                                """
                                SELECT s.id,p.id AS "planId",p.revision_id AS "revisionId",r.bucket_id AS "bucketId",
                                       r.object_key AS key,s.kind,s.target_region AS target,src.id AS "sourceId",
                                       src.region_id AS "sourceRegion",src.physical_key AS "sourceKey",src.profile AS "sourceProfile",
                                       s.target_profile AS "targetProfile",r.source_size AS "sourceSize",r.checksum,s.state,
                                       h.current_revision_id AS current,(j.class_id=h.storage_class_id AND EXISTS(
                                           SELECT 1 FROM storage_class_version v WHERE v.class_id=j.class_id AND v.is_current
                                           AND v.version=j.class_version)) AS "validClass"
                                FROM policy_step s JOIN policy_plan p ON p.id=s.plan_id JOIN evaluation_job j ON j.job_id=p.job_id
                                JOIN object_representation src ON src.id=s.source_representation_id JOIN object_revision r ON r.id=p.revision_id
                                JOIN object_head h ON h.bucket_id=r.bucket_id AND h.object_key=r.object_key
                                WHERE s.id=? FOR UPDATE OF p
                                """)
                        .param(id)
                        .query(Step.class)
                        .optional()
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!step.target().equals(worker.region())) {
            throw new AccessDeniedException("Command belongs to another region");
        }
        return step;
    }

    private boolean obsolete(Step step) {
        if ("CANCELLED".equals(step.state())) {
            return true;
        }
        if (step.revisionId().equals(step.current()) && step.validClass()) {
            return false;
        }
        return !step.kind().equals("RETIRE")
                || !jdbcClient
                        .sql(
                                """
                                SELECT EXISTS(SELECT FROM cleanup_revision WHERE revision_id=?)
                                    OR EXISTS(SELECT FROM object_representation WHERE id=? AND state IN ('RETIRING','SUPERSEDED'))
                                """)
                        .params(
                            step.revisionId(),
                            step.sourceId()
                        )
                        .query(Boolean.class)
                        .single();
    }

    private Lease lease(UUID step) {
        return jdbcClient
                .sql(
                        """
                        SELECT attempt_no AS number,instance_id AS instance,representation_id AS representation,
                               physical_key AS "physicalKey", lease_until>now() AS live,completed
                        FROM placement_attempt WHERE step_id=? ORDER BY attempt_no DESC LIMIT 1 FOR UPDATE
                        """)
                .param(step)
                .query(Lease.class)
                .optional()
                .orElse(null);
    }

    @Override
    public Attempt claim(
        Worker worker,
        UUID id
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO placement_process(instance_id,run_id) VALUES (?,?) ON CONFLICT DO NOTHING
                        """)
                .params(
                    worker.instance(),
                    worker.processRunId()
                )
                .update();
        boolean fenced =
                jdbcClient
                        .sql(
                                """
                                SELECT fenced FROM placement_process WHERE instance_id=? AND run_id=? FOR SHARE
                                """)
                        .params(
                            worker.instance(),
                            worker.processRunId()
                        )
                        .query(Boolean.class)
                        .single();
        if (fenced) {
            throw conflict();
        }
        var step = lock(
            worker,
            id
        );
        if (List.of(
            "DONE",
            "CANCELLED"
        ).contains(step.state())) {
            return ticket(
                step,
                0,
                null,
                null,
                true
            );
        }
        if (obsolete(step)) {
            cancel(step.id());
            return ticket(
                step,
                0,
                null,
                null,
                true
            );
        }
        var previous = lease(id);
        if ("WAITING".equals(step.state()) || previous != null && previous.live()) {
            return null;
        }
        boolean retiring = step.kind().equals("RETIRE");
        if (retiring) {
            if (hasPins(step.sourceId())) {
                return null;
            }
            jdbcClient
                    .sql(
                            "UPDATE object_representation SET state='RETIRING' WHERE id=? AND"
                                + " state='SUPERSEDED'")
                    .param(step.sourceId())
                    .update();
            if (!step.revisionId().equals(step.current())) {
                jdbcClient
                        .sql(
                                "UPDATE object_representation SET state='RETIRING' WHERE id=? AND"
                                    + " state='READY'")
                        .param(step.sourceId())
                        .update();
            }
            int changed =
                    jdbcClient
                            .sql(
                                    """
                                    UPDATE object_representation src SET state='RETIRING'
                                    WHERE id=? AND state='READY' AND
                                      (SELECT count(*) FROM (
                                         SELECT g.id FROM object_representation x JOIN region g ON g.id=x.region_id
                                         WHERE x.revision_id=? AND x.state='READY' AND x.id<>src.id AND g.state='SERVING'
                                         ORDER BY g.id FOR SHARE OF g
                                       ) AS serving_copies) >=
                                      (SELECT c.min_replicas FROM object_head h JOIN storage_class_version c ON c.class_id=h.storage_class_id
                                       WHERE h.current_revision_id=? AND c.is_current)
                                    """)
                            .params(
                                step.sourceId(),
                                step.revisionId(),
                                step.revisionId()
                            )
                            .update();
            if (changed > 0) {
                publishRoute(step);
            } else {
                String sourceState = state(step.sourceId());
                if ("READY".equals(sourceState)) {
                    // Membership can recover; keep the step eligible for redelivery.
                    return null;
                }
                if (!"RETIRING".equals(sourceState)) {
                    cancel(id);
                    return ticket(
                        step,
                        0,
                        null,
                        null,
                        true
                    );
                }
            }
        } else if (!"READY".equals(state(step.sourceId()))) {
            cancel(id);
            return ticket(
                step,
                0,
                null,
                null,
                true
            );
        }
        long number = previous == null ? 1 : previous.number() + 1;
        UUID rep = retiring ? step.sourceId() : UUID.randomUUID();
        String key = retiring ? step.sourceKey() : "representations/" + rep;
        jdbcClient
                .sql(
                        """
                        INSERT INTO placement_attempt(step_id,attempt_no,instance_id,representation_id,physical_key,process_run_id,lease_until,source_open)
                        VALUES (?,?,?,?,?,?,now()+interval '30 seconds',?)
                        """)
                .params(
                    id,
                    number,
                    worker.instance(),
                    rep,
                    key,
                    worker.processRunId(),
                    !retiring
                )
                .update();
        jdbcClient.sql("UPDATE policy_step SET state='RUNNING' WHERE id=?").param(id).update();
        return ticket(
            step,
            number,
            rep,
            key,
            false
        );
    }

    private Attempt ticket(
        Step step,
        long number,
        UUID rep,
        String key,
        boolean done
    ) {
        return new Attempt(
            step.id(),
            step.planId(),
            step.revisionId(),
            number,
            step.kind(),
            step.target(),
            step.sourceRegion(),
            step.sourceKey(),
            step.sourceProfile(),
            step.sourceSize(),
            step.checksum(),
            step.targetProfile(),
            rep,
            key,
            done
        );
    }

    private String state(UUID id) {
        return jdbcClient
                .sql("SELECT state FROM object_representation WHERE id=? FOR UPDATE")
                .param(id)
                .query(String.class)
                .single();
    }

    private void cancel(UUID id) {
        jdbcClient.sql("UPDATE policy_step SET state='CANCELLED' WHERE id=?").param(id).update();
    }

    private boolean hasPins(UUID representation) {
        return jdbcClient
                .sql(
                        """
                        SELECT EXISTS(SELECT 1 FROM placement_attempt a JOIN policy_step s ON s.id=a.step_id
                        WHERE s.source_representation_id=? AND a.source_open)
                        """)
                .param(representation)
                .query(Boolean.class)
                .single();
    }

    private void publishRoute(Step step) {
        jdbcClient
                .sql(
                        "UPDATE object_head SET catalog_revision=catalog_revision+1 WHERE"
                            + " bucket_id=? AND object_key=?")
                .params(
                    step.bucketId(),
                    step.key()
                )
                .update();
        catalogOutbox.enqueue(
            "catalog.events",
            step.bucketId() + "/" + step.key(),
            catalogRoutes.read(
                step.bucketId(),
                step.key(),
                null
            )
        );
    }

    @Override
    public void renew(
        Worker worker,
        UUID id,
        long attempt
    ) {
        var step = lock(
            worker,
            id
        );
        var lease = lease(id);
        if (lease == null
                || !lease.instance().equals(worker.instance())
                || lease.number() != attempt
                || !lease.live()
                || obsolete(step)) {
            throw conflict();
        }
        jdbcClient
                .sql(
                        "UPDATE placement_attempt SET lease_until=now()+interval '30 seconds' WHERE"
                            + " step_id=? AND attempt_no=?")
                .params(
                    id,
                    attempt
                )
                .update();
    }

    @Override
    public void release(
        Worker worker,
        UUID id,
        long attempt
    ) {
        if (jdbcClient
                        .sql(
                                """
                                UPDATE placement_attempt SET source_open=false WHERE step_id=? AND attempt_no=? AND instance_id=?
                                """)
                        .params(
                            id,
                            attempt,
                            worker.instance()
                        )
                        .update()
                != 1) {
            throw conflict();
        }
    }

    @Override
    public void complete(
        Worker worker,
        UUID id,
        Result result
    ) {
        var step = lock(
            worker,
            id
        );
        var lease = lease(id);
        if (lease == null
                || !lease.instance().equals(worker.instance())
                || result.attemptNo() != lease.number()
                || !lease.representation().equals(result.representationId())
                || !lease.physicalKey().equals(result.physicalKey())) {
            throw conflict();
        }
        if (lease.completed()) {
            return;
        }
        if (!lease.live()
                || obsolete(step)
                || !result.success()
                || !result.sourceReadFinished()
                || !step.checksum().equals(result.checksum())) {
            throw conflict();
        }
        if ("RETIRE".equals(step.kind())) {
            jdbcClient
                    .sql(
                            "UPDATE object_representation SET state='REMOVED' WHERE id=? AND"
                                + " state='RETIRING'")
                    .param(step.sourceId())
                    .update();
        } else {
            if (result.encodedLength() < 0
                    || !step.targetProfile().equals(result.profile())
                    || result.encodedChecksum() == null
                    || !result.encodedChecksum().matches("[a-f0-9]{64}")
                    || ("NONE".equals(result.profile())
                            && (step.sourceSize() != result.encodedLength()
                                    || !step.checksum().equals(result.encodedChecksum())))) {
                throw conflict();
            }
            var old =
                    jdbcClient
                            .sql(
                                    """
                                    UPDATE object_representation SET state='SUPERSEDED' WHERE revision_id=? AND region_id=? AND state='READY'
                                    RETURNING id
                                    """)
                            .params(
                                step.revisionId(),
                                step.target()
                            )
                            .query(UUID.class)
                            .optional();
            jdbcClient
                    .sql("INSERT INTO object_representation VALUES (?,?,?,?,?,?,?,'READY')")
                    .params(
                        result.representationId(),
                        step.revisionId(),
                        step.target(),
                        result.physicalKey(),
                        result.profile(),
                        result.encodedLength(),
                        result.encodedChecksum()
                    )
                    .update();
            old.ifPresent(
                    previous ->
                            jdbcClient
                                    .sql(
                                            """
                                            INSERT INTO policy_step(id,plan_id,kind,target_region,source_representation_id,target_profile,state)
                                            SELECT ?,?,'RETIRE',region_id,id,profile,'WAITING' FROM object_representation WHERE id=?
                                            """)
                                    .params(
                                        UUID.randomUUID(),
                                        step.planId(),
                                        previous
                                    )
                                    .update());
            publishRoute(step);
        }
        jdbcClient
                .sql(
                        "UPDATE placement_attempt SET completed=true,source_open=false WHERE"
                            + " step_id=? AND attempt_no=?")
                .params(
                    id,
                    result.attemptNo()
                )
                .update();
        jdbcClient.sql("UPDATE policy_step SET state='DONE' WHERE id=?").param(id).update();
        policySteps.dispatch(
            step.planId(),
            step.revisionId()
        );
    }

    private ResponseStatusException conflict() {
        return new ResponseStatusException(
            HttpStatus.CONFLICT,
            "Stale placement attempt"
        );
    }
}
