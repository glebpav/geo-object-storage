package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.UploadJournal;
import io.geostore.region.config.RegionalProcessRun;
import io.geostore.region.domain.model.Upload;
import io.geostore.region.domain.model.VerifiedUpload;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public class JdbcUploadJournal implements UploadJournal {
    private final JdbcClient jdbcClient;

    private final RegionalProcessRun regionalProcessRun;

    public JdbcUploadJournal(
        JdbcClient jdbcClient,
        RegionalProcessRun regionalProcessRun
    ) {
        this.jdbcClient = jdbcClient;
        this.regionalProcessRun = regionalProcessRun;
    }

    @Override
    public void begin(
        UUID representationId,
        String physicalKey,
        Upload upload
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO local_representation
                            (id, physical_key, owner_id, operation_id, bucket_id, object_key,
                             expected_revision, content_type, state, upload_run_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RECEIVING', ?)
                        """)
                .params(
                    representationId,
                    physicalKey,
                    upload.ownerId(),
                    upload.operationId(),
                    upload.bucketId(),
                    upload.key(),
                    upload.expectedRevision(),
                    upload.contentType(),
                    regionalProcessRun.id()
                )
                .update();
    }

    @Override
    public void verify(VerifiedUpload verifiedUpload) {
        int count =
                jdbcClient
                        .sql(
                                """
                                UPDATE local_representation SET state = 'VERIFIED', source_size = ?, checksum = ?
                                WHERE id = ? AND state = 'RECEIVING'
                                """)
                        .params(
                            verifiedUpload.sourceSize(),
                            verifiedUpload.checksum(),
                            verifiedUpload.representationId()
                        )
                        .update();
        if (count != 1) {
            throw new IllegalStateException("Upload attempt cannot be verified");
        }
    }

    @Override
    public void finish(
        UUID representationId,
        boolean accepted
    ) {
        jdbcClient
                .sql(
                        """
                        UPDATE local_representation SET state = ?
                        WHERE id = ? AND state IN ('RECEIVING', 'VERIFIED')
                        """)
                .params(
                    accepted ? "REGISTERED" : "DISCARDED",
                    representationId
                )
                .update();
    }

    @Override
    public List<VerifiedUpload> awaitingRegistration() {
        return jdbcClient
                .sql(
                        """
                        SELECT * FROM local_representation WHERE state = 'VERIFIED'
                          AND retry_after <= clock_timestamp()
                        ORDER BY retry_after, created_at LIMIT 32
                        """)
                .query(
                        (row, index) ->
                                new VerifiedUpload(
                                    new Upload(
                                        row.getObject(
                                            "owner_id",
                                            UUID.class
                                        ),
                                        row.getObject(
                                            "operation_id",
                                            UUID.class
                                        ),
                                        row.getObject(
                                            "bucket_id",
                                            UUID.class
                                        ),
                                        row.getString("object_key"),
                                        row.getObject(
                                            "expected_revision",
                                            UUID.class
                                        ),
                                        row.getString("content_type")
                                    ),
                                    row.getObject(
                                        "id",
                                        UUID.class
                                    ),
                                    row.getString("physical_key"),
                                    row.getLong("source_size"),
                                    row.getString("checksum")
                                ))
                .list();
    }

    @Override
    public List<String> claimAbandoned() {
        // A stopped writer cannot finish a simple PUT. Multipart sessions can resume on a peer.
        return jdbcClient.sql("""
                UPDATE local_representation SET state='ABANDONED', retry_after=now()+interval '30 seconds'
                WHERE id IN (
                  SELECT r.id FROM local_representation r WHERE r.retry_after <= now() AND (
                    r.state='ABANDONED' OR (
                      r.state='RECEIVING' AND EXISTS (SELECT 1 FROM stopped_upload_run f WHERE f.run_id=r.upload_run_id)
                      AND NOT EXISTS (SELECT 1 FROM multipart_session m WHERE m.id=r.id)))
                  ORDER BY r.retry_after, r.id LIMIT 32 FOR UPDATE SKIP LOCKED)
                RETURNING physical_key
                """).query(String.class).list();
    }

    @Override
    public void removedAbandoned(String physicalKey) {
        jdbcClient.sql("""
                UPDATE local_representation SET state='DISCARDED' WHERE physical_key=? AND state='ABANDONED'
                """).param(physicalKey).update();
    }

    public void defer(UUID representationId) {
        jdbcClient
                .sql(
                        """
                        UPDATE local_representation SET retry_after = now() + interval '30 seconds'
                        WHERE id = ? AND state = 'VERIFIED'
                        """)
                .param(representationId)
                .update();
    }
}
