package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.ObjectRoutes;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
public class CatalogRoutes implements ObjectRoutes {
    private record Head(
            UUID revisionId,
            long catalogRevision,
            long sourceSize,
            String contentType,
            String checksum) {}

    private final JdbcClient jdbcClient;

    public CatalogRoutes(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Route read(
        UUID bucketId,
        String key,
        UUID barrierId
    ) {
        var head =
                jdbcClient
                        .sql(
                                """
                                SELECT h.current_revision_id AS "revisionId", h.catalog_revision AS "catalogRevision",
                                       coalesce(r.source_size,0) AS "sourceSize", r.content_type AS "contentType",r.checksum
                                FROM object_head h LEFT JOIN object_revision r ON r.id=h.current_revision_id
                                WHERE h.bucket_id=? AND h.object_key=?
                                """)
                        .params(
                            bucketId,
                            key
                        )
                        .query(Head.class)
                        .optional();
        if (head.isEmpty() || head.get().revisionId() == null) {
            return new Route(
                bucketId,
                key,
                null,
                head.map(Head::catalogRevision).orElse(0L),
                true,
                0,
                null,
                null,
                List.of(),
                barrierId
            );
        }
        var h = head.get();
        var replicas =
                jdbcClient
                        .sql(
                                """
                                SELECT r.region_id AS "regionId", g.endpoint, r.id AS "representationId",
                                       r.physical_key AS "physicalKey", r.profile, r.encoded_length AS "encodedLength",
                                       r.encoded_checksum AS "encodedChecksum"
                                FROM object_representation r JOIN region g ON g.id=r.region_id
                                WHERE r.revision_id=? AND r.state='READY' AND g.state='SERVING' ORDER BY g.id
                                """)
                        .param(h.revisionId())
                        .query(Replica.class)
                        .list();
        return new Route(
            bucketId,
            key,
            h.revisionId(),
            h.catalogRevision(),
            false,
            h.sourceSize(),
            h.contentType(),
            h.checksum(),
            replicas,
            barrierId
        );
    }
}
