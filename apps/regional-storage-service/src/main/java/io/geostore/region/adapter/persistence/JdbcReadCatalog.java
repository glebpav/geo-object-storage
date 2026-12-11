package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.config.RegionalProcessRun;
import io.geostore.region.domain.model.CatalogRecord;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Repository
public class JdbcReadCatalog implements ReadCatalog {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final AccessRules accessRules;
    private final String regionId;
    private final String instanceId;
    private final UUID processId;

    public JdbcReadCatalog(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper,
        AccessRules accessRules,
        @Value("${REGION_ID}") String regionId,
        @Value("${INSTANCE_ID}") String instanceId,
        RegionalProcessRun regionalProcessRun
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.accessRules = accessRules;
        this.regionId = regionId;
        this.instanceId = instanceId;
        this.processId = regionalProcessRun.id();
    }

    @Override
    @Transactional
    public void apply(CatalogRecord record) {
        store(
            record,
            false
        );
    }

    @Override
    @Transactional
    public void refresh(CatalogRecord record) {
        store(
            record,
            true
        );
    }

    private void store(
        CatalogRecord record,
        boolean authoritative
    ) {
        if (record.bucketId() == null
                || record.key() == null
                || record.catalogRevision() < 1
                || (!record.deleted() && record.revisionId() == null)) {
            throw new IllegalArgumentException("Incomplete route snapshot");
        }
        jdbcClient
                .sql(
                        """
                        INSERT INTO route_head (bucket_id, object_key, catalog_revision, deleted, snapshot)
                        VALUES (?, ?, ?, ?, ?::jsonb)
                        ON CONFLICT (bucket_id, object_key) DO UPDATE
                        SET catalog_revision = excluded.catalog_revision, deleted = excluded.deleted, snapshot = excluded.snapshot
                        WHERE route_head.catalog_revision < excluded.catalog_revision
                           OR (? AND route_head.catalog_revision = excluded.catalog_revision
                               AND route_head.deleted = excluded.deleted
                               AND route_head.snapshot->>'revisionId' = excluded.snapshot->>'revisionId'
                               AND route_head.snapshot IS DISTINCT FROM excluded.snapshot)
                        """)
                .params(
                    record.bucketId(),
                    record.key(),
                    record.catalogRevision(),
                    record.deleted(),
                    objectMapper.writeValueAsString(record),
                    authoritative
                )
                .update();
    }

    @Override
    public boolean hasEntry(
        UUID bucketId,
        String key
    ) {
        return jdbcClient
                .sql(
                        """
                        SELECT EXISTS(SELECT 1 FROM route_head WHERE bucket_id=? AND object_key=? AND NOT deleted
                                      AND jsonb_array_length(snapshot->'replicas') > 0)
                        """)
                .params(
                    bucketId,
                    key
                )
                .query(Boolean.class)
                .single();
    }

    @Override
    @Transactional
    public Admission admit(
        UUID bucketId,
        String key,
        UUID subjectId,
        UUID expectedRevision,
        UUID expectedRepresentation,
        String expectedChecksum
    ) {
        accessRules.require(
            bucketId,
            subjectId,
            AccessRules.Action.READ
        );
        return admitChecked(
            bucketId,
            key,
            expectedRevision,
            expectedRepresentation,
            expectedChecksum
        );
    }

    Admission admitChecked(
        UUID bucketId,
        String key,
        UUID expectedRevision,
        UUID expectedRepresentation,
        String expectedChecksum
    ) {
        String snapshot =
                jdbcClient
                        .sql(
                                """
                                SELECT snapshot::text FROM route_head WHERE bucket_id=? AND object_key=? FOR SHARE
                                """)
                        .params(
                            bucketId,
                            key
                        )
                        .query(String.class)
                        .optional()
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                            HttpStatus.SERVICE_UNAVAILABLE,
                                            "Route unavailable"
                                        ));
        CatalogRecord record = objectMapper.readValue(
            snapshot,
            CatalogRecord.class
        );
        if (record.deleted()) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Object was deleted"
            );
        }
        if (expectedRevision != null && !expectedRevision.equals(record.revisionId())) {
            throw new ResponseStatusException(
                HttpStatus.PRECONDITION_FAILED,
                "Revision changed"
            );
        }
        var local =
                record.replicas().stream()
                        .filter(replica -> regionId.equals(replica.regionId()))
                        .findFirst();
        if (local.isEmpty()) {
            if (record.replicas().isEmpty()) {
                throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "No ready source"
                );
            }
            return new Admission(
                record,
                null,
                null
            );
        }
        var replica = local.get();
        if ((expectedRepresentation != null
                        && !expectedRepresentation.equals(replica.representationId()))
                || (expectedChecksum != null
                        && !expectedChecksum.equalsIgnoreCase(replica.encodedChecksum()))) {
            throw new ResponseStatusException(
                HttpStatus.PRECONDITION_FAILED,
                "Representation changed"
            );
        }
        var physicalKey =
                jdbcClient
                        .sql(
                                """
                                SELECT physical_key FROM local_representation WHERE id=? AND state IN ('VERIFIED','REGISTERED','PLACED')
                                FOR SHARE
                                """)
                        .param(replica.representationId())
                        .query(String.class)
                        .optional();
        if (physicalKey.isEmpty() || !physicalKey.get().equals(replica.physicalKey())) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "ROUTE_STALE"
            );
        }
        UUID readId = UUID.randomUUID();
        jdbcClient
                .sql(
                        """
                        INSERT INTO active_read(id, representation_id, instance_id, process_run_id)
                        VALUES (?,?,?,?)
                        """)
                .params(
                    readId,
                    replica.representationId(),
                    instanceId,
                    processId
                )
                .update();
        return new Admission(
            record,
            replica,
            readId
        );
    }

    @Override
    public void release(UUID readId) {
        jdbcClient.sql("DELETE FROM active_read WHERE id=?").param(readId).update();
    }
}
