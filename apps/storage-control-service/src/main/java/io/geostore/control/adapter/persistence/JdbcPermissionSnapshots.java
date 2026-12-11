package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.PermissionSnapshots;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

import java.util.UUID;

@Repository
public class JdbcPermissionSnapshots implements PermissionSnapshots {
    private final JdbcClient jdbcClient;

    public JdbcPermissionSnapshots(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Snapshot read(UUID bucketId) {
        long revision =
                jdbcClient
                        .sql("SELECT acl_revision FROM bucket WHERE id=?")
                        .param(bucketId)
                        .query(Long.class)
                        .single();
        var grants =
                jdbcClient
                        .sql(
                                """
                                SELECT subject_id AS "subjectId", role_key AS "role" FROM bucket_grant WHERE bucket_id=?
                                """)
                        .param(bucketId)
                        .query(Grant.class)
                        .list();
        var generations =
                jdbcClient
                        .sql(
                                "SELECT subject_id AS \"subjectId\",generation FROM link_generation"
                                    + " WHERE bucket_id=?")
                        .param(bucketId)
                        .query(Generation.class)
                        .list();
        var mode =
                jdbcClient
                        .sql("SELECT read_mode FROM bucket WHERE id=?")
                        .param(bucketId)
                        .query(String.class)
                        .single();
        return new Snapshot(
            bucketId,
            revision,
            grants,
            generations,
            mode
        );
    }
}
