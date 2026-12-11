package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.boundary.BrowserAdmission;
import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.domain.model.BrowserGrant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Repository
public class JdbcBrowserAdmission implements BrowserAdmission {
    private final JdbcReadCatalog jdbcReadCatalog;
    private final JdbcClient jdbcClient;
    private final AccessRules accessRules;

    public JdbcBrowserAdmission(
        JdbcReadCatalog jdbcReadCatalog,
        JdbcClient jdbcClient,
        AccessRules accessRules
    ) {
        this.jdbcReadCatalog = jdbcReadCatalog;
        this.jdbcClient = jdbcClient;
        this.accessRules = accessRules;
    }

    @Transactional
    public ReadCatalog.Admission admit(BrowserGrant grant) {
        String mode =
                jdbcClient
                        .sql("SELECT read_mode FROM bucket_acl WHERE bucket_id=? FOR SHARE")
                        .param(grant.bucketId())
                        .query(String.class)
                        .optional()
                        .orElseThrow(() -> new AccessDeniedException("Unknown bucket"));
        if (grant.publicRead()) {
            if (!"PUBLIC".equals(mode)) {
                throw new AccessDeniedException("Public reads closed");
            }
        } else {
            accessRules.require(
                grant.bucketId(),
                grant.ownerId(),
                AccessRules.Action.READ
            );
            boolean mayShare =
                    jdbcClient
                            .sql(
                                    """
                                    SELECT EXISTS(SELECT 1 FROM bucket_grant WHERE bucket_id=? AND subject_id=?
                                        AND role_key IN ('BUCKET_ADMIN','SHARE'))
                                    """)
                            .params(
                                grant.bucketId(),
                                grant.ownerId()
                            )
                            .query(Boolean.class)
                            .single();
            long generation =
                    jdbcClient
                            .sql(
                                    """
                                    SELECT generation FROM link_generation WHERE bucket_id=? AND subject_id=?
                                    """)
                            .params(
                                grant.bucketId(),
                                grant.ownerId()
                            )
                            .query(Long.class)
                            .optional()
                            .orElse(0L);
            if (!mayShare || generation != grant.generation()) {
                throw new AccessDeniedException("Link grant was revoked");
            }
        }
        var admission =
                jdbcReadCatalog.admitChecked(
                    grant.bucketId(),
                    grant.key(),
                    grant.revisionId(),
                    null,
                    null
                );
        if (!Instant.now().isBefore(grant.expiresAt())) {
            throw new AccessDeniedException("Link expired");
        }
        return admission;
    }
}
