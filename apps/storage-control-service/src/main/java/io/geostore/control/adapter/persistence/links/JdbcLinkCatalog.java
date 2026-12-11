package io.geostore.control.adapter.persistence.links;

import io.geostore.control.adapter.persistence.CatalogRoutes;
import io.geostore.control.application.boundary.links.LinkCatalog;
import io.geostore.control.domain.model.BucketCapabilities;
import io.geostore.control.domain.model.links.DownloadLinkRejected.Reason;
import io.geostore.control.domain.model.links.DownloadLinkRejected;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.UUID;

@Repository
public class JdbcLinkCatalog implements LinkCatalog {
    private final JdbcClient jdbcClient;
    private final CatalogRoutes catalogRoutes;

    public JdbcLinkCatalog(
        JdbcClient jdbcClient,
        CatalogRoutes catalogRoutes
    ) {
        this.jdbcClient = jdbcClient;
        this.catalogRoutes = catalogRoutes;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Current current(
        UUID bucketId,
        String key,
        UUID ownerId,
        boolean publicRead
    ) {
        long generation = 0;
        if (publicRead) {
            String mode =
                    jdbcClient
                            .sql("SELECT read_mode FROM bucket WHERE id=?")
                            .param(bucketId)
                            .query(String.class)
                            .optional()
                            .orElse("PRIVATE");
            if (!"PUBLIC".equals(mode)) {
                throw new DownloadLinkRejected(
                    Reason.ACCESS_WITHDRAWN,
                    "Public reads closed"
                );
            }
        } else {
            var roles =
                    jdbcClient
                            .sql(
                                    "SELECT role_key FROM bucket_grant WHERE bucket_id=? AND"
                                        + " subject_id=?")
                            .params(
                                bucketId,
                                ownerId
                            )
                            .query(String.class)
                            .list();
            if (!BucketCapabilities.from(roles).shareObjects()) {
                throw new DownloadLinkRejected(
                    Reason.ACCESS_WITHDRAWN,
                    "Read and share permissions required"
                );
            }
            generation =
                    jdbcClient
                            .sql(
                                    "SELECT generation FROM link_generation WHERE bucket_id=? AND"
                                        + " subject_id=?")
                            .params(
                                bucketId,
                                ownerId
                            )
                            .query(Long.class)
                            .optional()
                            .orElse(0L);
        }
        var route = catalogRoutes.read(
            bucketId,
            key,
            null
        );
        if (route.deleted()) {
            throw new DownloadLinkRejected(
                Reason.OBJECT_MISSING,
                "Object unavailable"
            );
        }
        var candidates =
                route.replicas().stream()
                        .map(
                                replica ->
                                        new Candidate(
                                            replica.regionId(),
                                            URI.create(replica.endpoint())
                                        ))
                        .toList();
        return new Current(
            route.revisionId(),
            generation,
            candidates
        );
    }
}
