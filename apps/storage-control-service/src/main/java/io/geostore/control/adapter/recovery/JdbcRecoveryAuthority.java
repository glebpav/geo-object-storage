package io.geostore.control.adapter.recovery;

import io.geostore.control.adapter.persistence.CatalogRoutes;
import io.geostore.control.adapter.persistence.OperationBarriers;
import io.geostore.control.application.boundary.recovery.RegionRecoveryAuthority;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Repository
public class JdbcRecoveryAuthority implements RegionRecoveryAuthority {
    private final CatalogRoutes catalogRoutes;
    private final OperationBarriers operationBarriers;
    private final JdbcClient jdbcClient;

    public JdbcRecoveryAuthority(
        CatalogRoutes catalogRoutes,
        OperationBarriers operationBarriers,
        JdbcClient jdbcClient
    ) {
        this.catalogRoutes = catalogRoutes;
        this.operationBarriers = operationBarriers;
        this.jdbcClient = jdbcClient;
    }

    @Override
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Snapshot snapshot(String region) {
        membershipLock();
        UUID generation = UUID.randomUUID();
        jdbcClient
                .sql(
                        "INSERT INTO region_recovery(region_id,generation,last_snapshot_at) VALUES"
                            + " (?,?,now()) ON CONFLICT(region_id) DO UPDATE SET"
                            + " generation=excluded.generation,last_snapshot_at=excluded.last_snapshot_at,admitted_at=NULL")
                .params(
                    region,
                    generation
                )
                .update();
        jdbcClient
                .sql("UPDATE region SET state='RECOVERING' WHERE id=? AND state='SERVING'")
                .param(region)
                .update();
        record Bucket(UUID bucketId, long revision, String readMode) {}
        var buckets =
                jdbcClient
                        .sql(
                                "SELECT id AS bucket_id,acl_revision AS revision,read_mode FROM"
                                    + " bucket ORDER BY id")
                        .query(Bucket.class)
                        .list();
        var acls = new ArrayList<Acl>();
        for (var bucket : buckets) {
            var grants =
                    jdbcClient
                            .sql(
                                    "SELECT subject_id,role_key AS role FROM bucket_grant WHERE"
                                        + " bucket_id=?")
                            .param(bucket.bucketId())
                            .query(Grant.class)
                            .list();
            var generations =
                    jdbcClient
                            .sql(
                                    "SELECT subject_id,generation FROM link_generation WHERE"
                                        + " bucket_id=?")
                            .param(bucket.bucketId())
                            .query(Generation.class)
                            .list();
            acls.add(
                    new Acl(
                        bucket.bucketId(),
                        bucket.revision(),
                        grants,
                        generations,
                        bucket.readMode()
                    ));
        }
        record Head(UUID bucketId, String key) {}
        var heads =
                jdbcClient
                        .sql(
                                "SELECT bucket_id,object_key AS key FROM object_head WHERE"
                                    + " catalog_revision>0 ORDER BY bucket_id,object_key")
                        .query(Head.class)
                        .list();
        var routes = new ArrayList<Route>();
        for (var head : heads) {
            var route = catalogRoutes.read(
                head.bucketId(),
                head.key(),
                null
            );
            var replicas =
                    route.revisionId() == null
                            ? List.<Replica>of()
                            : jdbcClient
                                    .sql(
                                            """
                                            SELECT r.region_id,g.endpoint,r.id AS representation_id,r.physical_key,r.profile,r.encoded_length,r.encoded_checksum
                                            FROM object_representation r JOIN region g ON g.id=r.region_id WHERE r.revision_id=? AND r.state='READY' ORDER BY g.id
                                            """)
                                    .param(route.revisionId())
                                    .query(Replica.class)
                                    .list();
            routes.add(
                    new Route(
                        route.bucketId(),
                        route.key(),
                        route.revisionId(),
                        route.catalogRevision(),
                        route.deleted(),
                        route.sourceSize(),
                        route.contentType(),
                        route.checksum(),
                        replicas,
                        null
                    ));
        }
        return new Snapshot(
            generation,
            acls,
            routes
        );
    }

    @Override
    @Transactional
    public Admission admit(
        String region,
        Proof proof
    ) {
        membershipLock();
        record Member(UUID generation, String state, long membershipRevision) {}
        var member =
                jdbcClient
                        .sql(
                                "SELECT g.generation,r.state,r.membership_revision FROM region r"
                                    + " LEFT JOIN region_recovery g ON g.region_id=r.id WHERE"
                                    + " r.id=? FOR UPDATE OF r")
                        .param(region)
                        .query(Member.class)
                        .single();
        if (proof.generation() == null || !proof.generation().equals(member.generation()))
            return new Admission(
                false,
                -1
            );
        var actual =
                jdbcClient
                        .sql(
                                """
                                SELECT encode(sha256(convert_to(jsonb_build_array(
                                  (SELECT coalesce(jsonb_agg(jsonb_build_array(id,acl_revision) ORDER BY id),'[]') FROM bucket WHERE acl_revision>0),
                                  (SELECT coalesce(jsonb_agg(jsonb_build_array(bucket_id,object_key,catalog_revision) ORDER BY bucket_id,object_key COLLATE "C"),'[]') FROM object_head WHERE catalog_revision>0)
                                )::text,'UTF8')),'hex')
                                """)
                        .query(String.class)
                        .single();
        if (!actual.equals(proof.manifest()))
            return new Admission(
                false,
                member.membershipRevision()
            );
        record Barrier(UUID id, long revision) {}
        var owed =
                jdbcClient
                        .sql(
                                "SELECT b.id,b.revision FROM operation_barrier b JOIN"
                                    + " barrier_region r ON b.id=r.barrier_id WHERE r.region_id=?"
                                    + " AND r.acknowledged_at IS NULL ORDER BY b.id")
                        .param(region)
                        .query(Barrier.class)
                        .list();
        for (var barrier : owed)
            operationBarriers.acknowledge(
                barrier.id(),
                region,
                barrier.revision()
            );
        if ("SERVING".equals(member.state()))
            return new Admission(
                true,
                member.membershipRevision()
            );
        long next = member.membershipRevision() + 1;
        jdbcClient
                .sql("UPDATE region SET state='SERVING',membership_revision=? WHERE id=?")
                .params(
                    next,
                    region
                )
                .update();
        jdbcClient
                .sql("UPDATE region_recovery SET admitted_at=now() WHERE region_id=?")
                .param(region)
                .update();
        return new Admission(
            true,
            next
        );
    }

    private void membershipLock() {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(4270051401)").query((rs, n) -> 1).single();
    }
}
