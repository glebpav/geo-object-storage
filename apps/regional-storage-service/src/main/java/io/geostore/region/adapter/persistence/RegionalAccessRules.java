package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.AccessRules;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public class RegionalAccessRules implements AccessRules {
    private final JdbcClient jdbcClient;

    public RegionalAccessRules(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    @Transactional
    public void require(
        UUID bucketId,
        UUID subjectId,
        Action action
    ) {
        var applied =
                jdbcClient
                        .sql("SELECT applied_revision FROM bucket_acl WHERE bucket_id=? FOR SHARE")
                        .param(bucketId)
                        .query(Long.class)
                        .optional();
        if (applied.isEmpty()) {
            throw new AccessDeniedException("No regional bucket grant");
        }
        var roles =
                jdbcClient
                        .sql(
                                """
                                SELECT role_key FROM bucket_grant WHERE bucket_id=? AND subject_id=?
                                """)
                        .params(
                            bucketId,
                            subjectId
                        )
                        .query(String.class)
                        .list();
        if (roles.contains("BUCKET_ADMIN")
                || roles.contains("EDITOR")
                || (action == Action.READ && roles.contains("READER"))) {
            return;
        }
        throw new AccessDeniedException("Missing bucket permission");
    }
}
