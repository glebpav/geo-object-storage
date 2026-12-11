package io.geostore.region.adapter.scheduling;

import io.geostore.region.adapter.control.ControlClient;
import io.geostore.region.domain.model.CatalogRecord;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Component
public class ReplicaAuditor {
    private static final Logger LOG = LoggerFactory.getLogger(ReplicaAuditor.class);
    private final JdbcClient jdbcClient;
    private final S3ReplicaVerifier s3ReplicaVerifier;
    private final String instanceId;
    private final UUID processId;
    private final ControlClient controlClient;
    private final TransactionTemplate transactionTemplate;

    public ReplicaAuditor(
        JdbcClient jdbcClient,
        S3ReplicaVerifier s3ReplicaVerifier,
        ControlClient controlClient,
        TransactionTemplate transactionTemplate,
        @Value("${INSTANCE_ID}") String instanceId,
        io.geostore.region.config.RegionalProcessRun run
    ) {
        this.jdbcClient = jdbcClient;
        this.s3ReplicaVerifier = s3ReplicaVerifier;
        this.instanceId = instanceId;
        this.processId = run.id();
        this.controlClient = controlClient;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * The initial failed read prioritizes independent checks. It never withdraws a copy on its own.
     */
    public void suspect(
        UUID revision,
        CatalogRecord.Replica replica
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO replica_audit(representation_id,revision_id,physical_key,encoded_length,encoded_checksum)
                        VALUES (?,?,?,?,?) ON CONFLICT(representation_id) DO UPDATE
                        SET due_at=least(replica_audit.due_at,now()) WHERE replica_audit.claim_id IS NULL
                          AND replica_audit.first_problem_at IS NULL AND NOT replica_audit.retired
                        """)
                .params(
                    replica.representationId(),
                    revision,
                    replica.physicalKey(),
                    replica.encodedLength(),
                    replica.encodedChecksum()
                )
                .update();
    }

    @Scheduled(fixedDelayString = "${replica-audit.discover-ms:60000}")
    public void discover() {
        transactionTemplate.executeWithoutResult(
                status -> {
                    if (!jdbcClient
                            .sql("SELECT pg_try_advisory_xact_lock(76001301)")
                            .query(Boolean.class)
                            .single()) return;
                    var page =
                            jdbcClient
                                    .sql(
                                            """
                                            SELECT h.bucket_id,h.object_key,h.snapshot FROM route_head h CROSS JOIN replica_audit_scan c
                                            WHERE NOT h.deleted AND (c.bucket_id IS NULL OR (h.bucket_id,h.object_key)>(c.bucket_id,c.object_key))
                                            ORDER BY h.bucket_id,h.object_key LIMIT 64
                                            """)
                                    .query(
                                            (rs, n) ->
                                                    new Item(
                                                        rs.getObject(
                                                            1,
                                                            UUID.class
                                                        ),
                                                        rs.getString(2),
                                                        rs.getString(3)
                                                    ))
                                    .list();
                    for (var item : page) {
                        jdbcClient
                                .sql(
                                        """
                                        INSERT INTO replica_audit(representation_id,revision_id,physical_key,encoded_length,encoded_checksum)
                                        SELECT l.id,(s->>'revisionId')::uuid,l.physical_key,(r->>'encodedLength')::bigint,r->>'encodedChecksum'
                                        FROM (SELECT ?::jsonb s) t CROSS JOIN LATERAL jsonb_array_elements(s->'replicas') r
                                        JOIN local_representation l ON l.id=(r->>'representationId')::uuid AND l.physical_key=r->>'physicalKey'
                                        WHERE l.state IN ('REGISTERED','VERIFIED','PLACED') ON CONFLICT DO NOTHING
                                        """)
                                .param(item.snapshot)
                                .update();
                    }
                    var last = page.size() < 64 ? null : page.getLast();
                    jdbcClient
                            .sql(
                                    "UPDATE replica_audit_scan SET"
                                        + " bucket_id=:bucket,object_key=:key WHERE singleton")
                            .param(
                                "bucket",
                                last == null ? null : last.bucket,
                                java.sql.Types.OTHER
                            )
                            .param(
                                "key",
                                last == null ? null : last.key,
                                java.sql.Types.VARCHAR
                            )
                            .update();
                });
    }

    private record Item(UUID bucket, String key, String snapshot) {}

    private record Audit(
            UUID id,
            UUID revision,
            String key,
            long bytes,
            String checksum,
            Instant first,
            String prior,
            UUID claim) {}

    @Scheduled(fixedDelayString = "${replica-audit.check-ms:3000}")
    public void check() {
        var requests =
                transactionTemplate.execute(
                        status ->
                                jdbcClient
                                        .sql(
                                                """
                                                WITH picked AS (SELECT representation_id FROM replica_audit WHERE due_at<=now() AND NOT retired
                                                     ORDER BY due_at,representation_id LIMIT 1 FOR UPDATE SKIP LOCKED)
                                                UPDATE replica_audit a SET claim_id=gen_random_uuid(),due_at=clock_timestamp()+interval '90 seconds'
                                                FROM picked p WHERE a.representation_id=p.representation_id
                                                RETURNING a.representation_id,a.revision_id,a.physical_key,a.encoded_length,a.encoded_checksum,
                                                    a.first_problem_at,a.problem,a.claim_id
                                                """)
                                        .query(
                                                (rs, n) ->
                                                        new Audit(
                                                            rs.getObject(
                                                                1,
                                                                UUID.class
                                                            ),
                                                            rs.getObject(
                                                                2,
                                                                UUID.class
                                                            ),
                                                            rs.getString(3),
                                                            rs.getLong(4),
                                                            rs.getString(5),
                                                            rs.getTimestamp(6) == null
                                                                        ? null
                                                                        : rs.getTimestamp(6)
                                                                                .toInstant(),
                                                            rs.getString(7),
                                                            rs.getObject(
                                                                8,
                                                                UUID.class
                                                            )
                                                        ))
                                        .list());
        for (var audit : requests) {
            try {
                var pin =
                        transactionTemplate.execute(
                                status -> {
                                    var matches =
                                            jdbcClient
                                                    .sql(
                                                            """
                                                            SELECT id FROM local_representation WHERE id=? AND physical_key=?
                                                            AND state IN ('REGISTERED','VERIFIED','PLACED','RECOVERING') FOR SHARE
                                                            """)
                                                    .params(
                                                        audit.id,
                                                        audit.key
                                                    )
                                                    .query(UUID.class)
                                                    .optional();
                                    if (matches.isEmpty()) return null;
                                    UUID read = UUID.randomUUID();
                                    jdbcClient
                                            .sql(
                                                    "INSERT INTO"
                                                        + " active_read(id,representation_id,instance_id,process_run_id)"
                                                        + " VALUES (?,?,?,?)")
                                            .params(
                                                read,
                                                audit.id,
                                                instanceId,
                                                processId
                                            )
                                            .update();
                                    return read;
                                });
                if (pin == null) {
                    jdbcClient
                            .sql(
                                    "UPDATE replica_audit SET retired=true,claim_id=NULL WHERE"
                                        + " representation_id=? AND claim_id=?")
                            .params(
                                audit.id,
                                audit.claim
                            )
                            .update();
                    continue;
                }
                String problem;
                try {
                    problem = s3ReplicaVerifier.inspect(
                        audit.key,
                        audit.bytes,
                        audit.checksum
                    );
                } finally {
                    jdbcClient.sql("DELETE FROM active_read WHERE id=?").param(pin).update();
                }
                if (problem == null) {
                    jdbcClient
                            .sql(
                                    """
                                    WITH verified AS (
                                      UPDATE replica_audit SET claim_id=NULL,first_problem_at=NULL,problem=NULL,due_at=now()+interval '6 hours'
                                      WHERE representation_id=? AND claim_id=? RETURNING representation_id,physical_key
                                    )
                                    UPDATE local_representation p SET state='PLACED' FROM verified v
                                    WHERE p.id=v.representation_id AND p.physical_key=v.physical_key AND p.state='RECOVERING'
                                    """)
                            .params(
                                audit.id,
                                audit.claim
                            )
                            .update();
                } else if (!problem.equals(audit.prior) || audit.first == null) {
                    jdbcClient
                            .sql(
                                    """
                                    UPDATE replica_audit SET claim_id=NULL,first_problem_at=clock_timestamp(),problem=?,
                                        due_at=now()+interval '10 seconds' WHERE representation_id=? AND claim_id=?
                                    """)
                            .params(
                                problem,
                                audit.id,
                                audit.claim
                            )
                            .update();
                } else {
                    var evidence =
                            Map.of(
                                "revisionId",
                                audit.revision,
                                "physicalKey",
                                audit.key,
                                "condition",
                                problem,
                                "firstObservedAt",
                                audit.first,
                                "confirmedAt",
                                Instant.now()
                            );
                    controlClient
                            .api()
                            .put()
                            .uri(
                                "/internal/v1/representations/{id}/loss",
                                audit.id
                            )
                            .body(evidence)
                            .retrieve()
                            .toBodilessEntity();
                    jdbcClient
                            .sql(
                                    """
                                    UPDATE replica_audit SET claim_id=NULL,retired=true WHERE representation_id=? AND claim_id=?
                                    """)
                            .params(
                                audit.id,
                                audit.claim
                            )
                            .update();
                }
            } catch (RuntimeException inconclusive) {
                LOG.warn(
                    "Replica verification awaiting retry ({})",
                    inconclusive.getClass().getSimpleName()
                );
                // An inconclusive check clears previous evidence and requires two positive
                // observations again.
                jdbcClient
                        .sql(
                                """
                                UPDATE replica_audit SET claim_id=NULL,first_problem_at=NULL,problem=NULL,
                                    due_at=now()+interval '30 seconds' WHERE representation_id=? AND claim_id=?
                                """)
                        .params(
                            audit.id,
                            audit.claim
                        )
                        .update();
            }
        }
    }
}
