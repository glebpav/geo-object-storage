package io.geostore.region.adapter.recovery;

import io.geostore.region.adapter.scheduling.ReplicaAuditor;
import io.geostore.region.adapter.scheduling.S3ReplicaVerifier;
import io.geostore.region.application.boundary.PermissionsProjection;
import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.domain.model.CatalogRecord;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.io.*;
import java.security.*;
import java.util.*;

@Repository
public class RegionalGate {
    public record Offset(String topic, int partition, long next) {}

    public record Gate(String state, UUID generation) {}

    public record Snapshot(
            UUID generation,
            List<PermissionsProjection.Snapshot> buckets,
            List<CatalogRecord> objects) {}

    private final JdbcClient jdbcClient;
    private final ReadCatalog readCatalog;
    private final PermissionsProjection permissionsProjection;
    private final S3ReplicaVerifier s3ReplicaVerifier;
    private final ReplicaAuditor replicaAuditor;
    private final String region;
    private volatile UUID admittedGeneration;

    public RegionalGate(
        JdbcClient jdbcClient,
        ReadCatalog readCatalog,
        PermissionsProjection permissionsProjection,
        S3ReplicaVerifier s3ReplicaVerifier,
        ReplicaAuditor replicaAuditor,
        @Value("${REGION_ID}") String region
    ) {
        this.jdbcClient = jdbcClient;
        this.readCatalog = readCatalog;
        this.permissionsProjection = permissionsProjection;
        this.s3ReplicaVerifier = s3ReplicaVerifier;
        this.replicaAuditor = replicaAuditor;
        this.region = region;
    }

    public Gate status() {
        return jdbcClient
                .sql("SELECT state,generation FROM region_gate WHERE region_id=?")
                .param(region)
                .query(Gate.class)
                .optional()
                .orElse(new Gate(
                    "CLOSED",
                    null
                ));
    }

    public boolean serving() {
        UUID local = admittedGeneration;
        if (local == null) return false;
        return jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT FROM region_gate WHERE region_id=? AND generation=?"
                            + " AND state='SERVING')")
                .params(
                    region,
                    local
                )
                .query(Boolean.class)
                .single();
    }

    public void heartbeat() {
        jdbcClient
                .sql(
                        "UPDATE region_gate SET live_until=now()+interval '15 seconds' WHERE"
                            + " region_id=? AND generation=? AND state='SERVING' AND (live_until IS"
                            + " NULL OR live_until<now()+interval '10 seconds')")
                .params(
                    region,
                    admittedGeneration
                )
                .update();
    }

    public boolean hasLivePeer() {
        return jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT FROM region_gate WHERE region_id=? AND"
                            + " state='SERVING' AND live_until>now())")
                .param(region)
                .query(Boolean.class)
                .single();
    }

    public List<Offset> offsets() {
        return jdbcClient
                .sql(
                        "SELECT topic,partition_no AS partition,next_offset AS next FROM"
                            + " catalog_offset")
                .query(Offset.class)
                .list();
    }

    public String manifest() {
        return jdbcClient
                .sql(
                        """
                        SELECT encode(sha256(convert_to(jsonb_build_array(
                          (SELECT coalesce(jsonb_agg(jsonb_build_array(bucket_id,applied_revision) ORDER BY bucket_id),'[]') FROM bucket_acl WHERE applied_revision>0),
                          (SELECT coalesce(jsonb_agg(jsonb_build_array(bucket_id,object_key,catalog_revision) ORDER BY bucket_id,object_key COLLATE "C"),'[]') FROM route_head WHERE catalog_revision>0)
                        )::text,'UTF8')),'hex')
                        """)
                .query(String.class)
                .single();
    }

    public boolean takeCoordinatorLock() {
        return jdbcClient
                .sql("SELECT pg_try_advisory_xact_lock(80043191)")
                .query(Boolean.class)
                .single();
    }

    public void disable() {
        jdbcClient
                .sql(
                        "INSERT INTO region_gate(region_id,state,membership_revision) VALUES"
                            + " (?,'CLOSED',0) ON CONFLICT(region_id) DO UPDATE SET"
                            + " state='CLOSED',generation=NULL,live_until=NULL")
                .param(region)
                .update();
        admittedGeneration = null;
    }

    @Transactional
    public void install(
        Snapshot snapshot,
        List<Offset> starting
    ) {
        jdbcClient.sql("DELETE FROM route_head").update();
        jdbcClient.sql("DELETE FROM bucket_grant").update();
        jdbcClient.sql("DELETE FROM link_generation").update();
        jdbcClient.sql("DELETE FROM bucket_acl").update();
        jdbcClient.sql("DELETE FROM catalog_offset").update();
        for (var acl : snapshot.buckets()) permissionsProjection.replace(acl);
        for (var record : snapshot.objects()) {
            readCatalog.apply(record);
            for (var replica : record.replicas()) {
                if (!region.equals(replica.regionId())) continue;
                boolean known =
                        jdbcClient
                                .sql(
                                        "SELECT EXISTS(SELECT FROM local_representation WHERE id=?"
                                            + " AND physical_key=? AND state IN"
                                            + " ('REGISTERED','VERIFIED','PLACED'))")
                                .params(
                                    replica.representationId(),
                                    replica.physicalKey()
                                )
                                .query(Boolean.class)
                                .single();
                if (!known) recoverPhysical(
                    record,
                    replica
                );
            }
        }
        for (var position : starting) {
            jdbcClient
                    .sql("INSERT INTO catalog_offset VALUES (?,?,?)")
                    .params(
                        position.topic(),
                        position.partition(),
                        position.next()
                    )
                    .update();
        }
        jdbcClient
                .sql(
                        "INSERT INTO region_gate(region_id,state,membership_revision,generation)"
                            + " VALUES (?,'CATCHING_UP',0,?) ON CONFLICT(region_id) DO UPDATE SET"
                            + " state='CATCHING_UP',generation=excluded.generation")
                .params(
                    region,
                    snapshot.generation()
                )
                .update();
    }

    private void recoverPhysical(
        CatalogRecord record,
        CatalogRecord.Replica replica
    ) {
        String problem = s3ReplicaVerifier.inspect(
            replica.physicalKey(),
            replica.encodedLength(),
            replica.encodedChecksum()
        );
        String state = problem == null ? "PLACED" : "RECOVERING";
        jdbcClient
                .sql(
                        """
                        INSERT INTO local_representation(id,physical_key,state,bucket_id,object_key,source_size,checksum,content_type,encoded_length,encoded_checksum,recovered_from_catalog)
                        VALUES(?,?,?,?,?,?,?,?,?,?,true) ON CONFLICT(id) DO UPDATE SET state=excluded.state,recovered_from_catalog=true
                        WHERE local_representation.physical_key=excluded.physical_key
                        """)
                .params(
                    replica.representationId(),
                    replica.physicalKey(),
                    state,
                    record.bucketId(),
                    record.key(),
                    record.sourceSize(),
                    record.checksum(),
                    record.contentType(),
                    replica.encodedLength(),
                    replica.encodedChecksum()
                )
                .update();
        if (problem != null) replicaAuditor.suspect(
            record.revisionId(),
            replica
        );
    }

    public void admit(
        UUID generation,
        long membershipRevision
    ) {
        if (jdbcClient
                        .sql(
                                "UPDATE region_gate SET"
                                    + " state='SERVING',membership_revision=?,live_until=now()+interval"
                                    + " '15 seconds' WHERE region_id=? AND generation=?")
                        .params(
                            membershipRevision,
                            region,
                            generation
                        )
                        .update()
                == 1) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support
                                    .TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    admittedGeneration = generation;
                                }
                            });
        }
    }
}
