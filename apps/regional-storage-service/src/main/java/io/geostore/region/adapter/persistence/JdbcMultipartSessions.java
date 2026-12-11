package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.MultipartSessions;
import io.geostore.region.application.boundary.UploadJournal;
import io.geostore.region.domain.model.MultipartSession;
import io.geostore.region.domain.model.Upload;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

@Repository
public class JdbcMultipartSessions implements MultipartSessions {
    private static final String SELECT =
            """
            SELECT s.*,r.physical_key,r.object_key,r.expected_revision,r.content_type
            FROM multipart_session s JOIN local_representation r ON r.id=s.id
            """;
    private final JdbcClient jdbcClient;
    private final UploadJournal uploadJournal;

    public JdbcMultipartSessions(
        JdbcClient jdbcClient,
        UploadJournal uploadJournal
    ) {
        this.jdbcClient = jdbcClient;
        this.uploadJournal = uploadJournal;
    }

    @Transactional
    public UUID create(
        Upload upload,
        MultipartSession.Manifest manifest
    ) {
        String identity =
                upload.ownerId()
                        + "/"
                        + upload.bucketId()
                        + "/"
                        + upload.operationId()
                        + "/"
                        + manifest.attemptId();
        jdbcClient
                .sql("SELECT pg_advisory_xact_lock(hashtextextended(?,0))")
                .param(identity)
                .query((row, index) -> 1)
                .single();
        var existing =
                jdbcClient
                        .sql(
                                SELECT
                                        + " WHERE s.owner_id=? AND s.bucket_id=? AND"
                                        + " s.operation_id=? AND s.attempt_id=?")
                        .params(
                            upload.ownerId(),
                            upload.bucketId(),
                            upload.operationId(),
                            manifest.attemptId()
                        )
                        .query(this::session)
                        .optional();
        if (existing.isPresent()) {
            var previous = existing.get();
            if (!previous.upload().equals(upload) || !previous.manifest().equals(manifest)) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Multipart attempt fingerprint changed"
                );
            }
            return previous.id();
        }
        UUID id = UUID.randomUUID();
        uploadJournal.begin(
            id,
            "representations/" + id,
            upload
        );
        jdbcClient
                .sql(
                        """
                        INSERT INTO multipart_session
                        (id,owner_id,bucket_id,operation_id,attempt_id,source_bytes,part_bytes,source_checksum,state)
                        VALUES (?,?,?,?,?,?,?,?,'ACTIVE')
                        """)
                .params(
                    id,
                    upload.ownerId(),
                    upload.bucketId(),
                    upload.operationId(),
                    manifest.attemptId(),
                    manifest.sourceBytes(),
                    manifest.partBytes(),
                    manifest.sourceChecksum()
                )
                .update();
        return id;
    }

    @Transactional
    public <T> T locked(
        MultipartSession.Key key,
        boolean exclusive,
        Function<MultipartSession, T> work
    ) {
        var session =
                jdbcClient
                        .sql(
                                SELECT
                                        + " WHERE s.id=? AND s.bucket_id=? AND s.owner_id=? "
                                        + (exclusive ? "FOR UPDATE OF s" : "FOR SHARE OF s"))
                        .params(
                            key.sessionId(),
                            key.bucketId(),
                            key.ownerId()
                        )
                        .query(this::session)
                        .optional()
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                            HttpStatus.NOT_FOUND,
                                            "Unknown upload session"
                                        ));
        return work.apply(session);
    }

    public List<MultipartSession.Part> parts(UUID id) {
        return jdbcClient
                .sql(
                        """
                        SELECT part_number,checksum,receipt FROM multipart_part WHERE session_id=?
                        AND receipt IS NOT NULL ORDER BY part_number
                        """)
                .param(id)
                .query(
                        (row, idx) ->
                                new MultipartSession.Part(
                                    row.getInt(1),
                                    row.getString(2),
                                    row.getString(3)
                                ))
                .list();
    }

    public void attach(
        UUID id,
        String storeUploadId
    ) {
        jdbcClient
                .sql("UPDATE multipart_session SET store_upload_id=?, touched_at=now() WHERE id=?")
                .params(
                    storeUploadId,
                    id
                )
                .update();
    }

    public void state(
        UUID id,
        String state
    ) {
        jdbcClient
                .sql("UPDATE multipart_session SET state=?, touched_at=now() WHERE id=?")
                .params(
                    state,
                    id
                )
                .update();
    }

    public void reservePart(
        UUID id,
        int number,
        String checksum
    ) {
        int updated =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO multipart_part(session_id,part_number,checksum) VALUES(?,?,?)
                                ON CONFLICT(session_id,part_number) DO UPDATE SET checksum=excluded.checksum
                                WHERE multipart_part.checksum=excluded.checksum
                                """)
                        .params(
                            id,
                            number,
                            checksum
                        )
                        .update();
        if (updated != 1) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Part was reserved with another checksum"
            );
        }
        jdbcClient
                .sql("UPDATE multipart_session SET touched_at=now() WHERE id=?")
                .param(id)
                .update();
    }

    public void acceptPart(
        UUID id,
        int number,
        String receipt
    ) {
        jdbcClient
                .sql("UPDATE multipart_part SET receipt=? WHERE session_id=? AND part_number=?")
                .params(
                    receipt,
                    id,
                    number
                )
                .update();
    }

    public boolean stillIdle(
        UUID id,
        long quietSeconds
    ) {
        return jdbcClient
                .sql(
                        """
                        SELECT EXISTS(SELECT 1 FROM multipart_session WHERE id=? AND state='ACTIVE'
                        AND touched_at < now() - (? * interval '1 second'))
                        """)
                .params(
                    id,
                    quietSeconds
                )
                .query(Boolean.class)
                .single();
    }

    public List<MultipartSession.Key> due(
        String state,
        long quietSeconds
    ) {
        return jdbcClient
                .sql(
                        """
                        SELECT bucket_id,owner_id,id FROM multipart_session WHERE state=?
                        AND touched_at < now() - (? * interval '1 second') ORDER BY touched_at LIMIT 32
                        """)
                .params(
                    state,
                    quietSeconds
                )
                .query(
                        (row, index) ->
                                new MultipartSession.Key(
                                    row.getObject(
                                        1,
                                        UUID.class
                                    ),
                                    row.getObject(
                                        2,
                                        UUID.class
                                    ),
                                    row.getObject(
                                        3,
                                        UUID.class
                                    )
                                ))
                .list();
    }

    private MultipartSession session(
        ResultSet row,
        int index
    ) throws SQLException {
        var upload =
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
                );
        var manifest =
                new MultipartSession.Manifest(
                    row.getObject(
                        "attempt_id",
                        UUID.class
                    ),
                    row.getLong("source_bytes"),
                    row.getInt("part_bytes"),
                    row.getString("source_checksum")
                );
        return new MultipartSession(
            row.getObject(
                "id",
                UUID.class
            ),
            upload,
            manifest,
            row.getString("physical_key"),
            row.getString("store_upload_id"),
            row.getString("state")
        );
    }
}
