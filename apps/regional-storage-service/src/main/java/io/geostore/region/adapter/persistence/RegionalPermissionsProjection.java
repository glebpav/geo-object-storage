package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.PermissionsProjection;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public class RegionalPermissionsProjection implements PermissionsProjection {
    private final JdbcClient jdbcClient;

    public RegionalPermissionsProjection(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    @Transactional
    public boolean apply(Event event) {
        long current = lock(event.bucketId());
        if (current >= event.revision()) {
            return true;
        }
        if (current + 1 != event.revision()) {
            return false;
        }
        if ("GRANT".equals(event.action())) {
            grant(
                event.bucketId(),
                new Grant(
                    event.subjectId(),
                    event.role()
                )
            );
        } else if ("REVOKE".equals(event.action())) {
            jdbcClient
                    .sql(
                            "DELETE FROM bucket_grant WHERE bucket_id=? AND subject_id=? AND"
                                + " role_key=?")
                    .params(
                        event.bucketId(),
                        event.subjectId(),
                        event.role()
                    )
                    .update();
            if (event.generation() != null) {
                generation(
                    event.bucketId(),
                    event.subjectId(),
                    event.generation()
                );
            }
        } else if ("MODE".equals(event.action())) {
            jdbcClient
                    .sql("UPDATE bucket_acl SET read_mode=? WHERE bucket_id=?")
                    .params(
                        event.readMode(),
                        event.bucketId()
                    )
                    .update();
        } else {
            throw new IllegalArgumentException("Unknown grant action");
        }
        advance(
            event.bucketId(),
            event.revision()
        );
        return true;
    }

    @Override
    @Transactional
    public void replace(Snapshot snapshot) {
        if (lock(snapshot.bucketId()) >= snapshot.revision()) {
            return;
        }
        jdbcClient
                .sql("DELETE FROM bucket_grant WHERE bucket_id=?")
                .param(snapshot.bucketId())
                .update();
        for (Grant grant : snapshot.grants()) {
            grant(
                snapshot.bucketId(),
                grant
            );
        }
        jdbcClient
                .sql("DELETE FROM link_generation WHERE bucket_id=?")
                .param(snapshot.bucketId())
                .update();
        if (snapshot.generations() != null) {
            for (var item : snapshot.generations()) {
                generation(
                    snapshot.bucketId(),
                    item.subjectId(),
                    item.generation()
                );
            }
        }
        jdbcClient
                .sql("UPDATE bucket_acl SET read_mode=? WHERE bucket_id=?")
                .params(
                    snapshot.readMode() == null ? "PRIVATE" : snapshot.readMode(),
                    snapshot.bucketId()
                )
                .update();
        advance(
            snapshot.bucketId(),
            snapshot.revision()
        );
    }

    private long lock(UUID bucketId) {
        jdbcClient
                .sql(
                        "INSERT INTO bucket_acl(bucket_id,applied_revision) VALUES (?,0) ON"
                            + " CONFLICT DO NOTHING")
                .param(bucketId)
                .update();
        return jdbcClient
                .sql("SELECT applied_revision FROM bucket_acl WHERE bucket_id=? FOR UPDATE")
                .param(bucketId)
                .query(Long.class)
                .single();
    }

    private void generation(
        UUID bucket,
        UUID subject,
        long value
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO link_generation VALUES (?,?,?) ON CONFLICT(bucket_id,subject_id)
                        DO UPDATE SET generation=excluded.generation
                        """)
                .params(
                    bucket,
                    subject,
                    value
                )
                .update();
    }

    private void advance(
        UUID bucketId,
        long revision
    ) {
        jdbcClient
                .sql("UPDATE bucket_acl SET applied_revision=? WHERE bucket_id=?")
                .params(
                    revision,
                    bucketId
                )
                .update();
    }

    private void grant(
        UUID bucketId,
        Grant grant
    ) {
        jdbcClient
                .sql("INSERT INTO bucket_grant VALUES (?,?,?) ON CONFLICT DO NOTHING")
                .params(
                    bucketId,
                    grant.subjectId(),
                    grant.role()
                )
                .update();
    }
}
