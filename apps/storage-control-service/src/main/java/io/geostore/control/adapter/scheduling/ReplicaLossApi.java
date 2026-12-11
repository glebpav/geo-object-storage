package io.geostore.control.adapter.scheduling;

import io.geostore.control.adapter.persistence.CatalogOutbox;
import io.geostore.control.adapter.persistence.CatalogRoutes;
import io.geostore.control.adapter.web.RegionIdentity;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@RestController
class ReplicaLossApi {
    private final RegionIdentity regionIdentity;
    private final ReplicaLossCatalog replicaLossCatalog;

    ReplicaLossApi(
        RegionIdentity regionIdentity,
        ReplicaLossCatalog replicaLossCatalog
    ) {
        this.regionIdentity = regionIdentity;
        this.replicaLossCatalog = replicaLossCatalog;
    }

    record Evidence(
            UUID revisionId,
            String physicalKey,
            String condition,
            Instant firstObservedAt,
            Instant confirmedAt) {}

    @PutMapping("/internal/v1/representations/{id}/loss")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody Evidence evidence
    ) {
        replicaLossCatalog.accept(
            regionIdentity.region(jwt),
            id,
            evidence
        );
    }
}

@Repository
class ReplicaLossCatalog {
    private final JdbcClient jdbcClient;
    private final CatalogRoutes catalogRoutes;
    private final CatalogOutbox catalogOutbox;
    private final EvaluationSignals evaluationSignals;

    ReplicaLossCatalog(
        JdbcClient jdbcClient,
        CatalogRoutes catalogRoutes,
        CatalogOutbox catalogOutbox,
        EvaluationSignals evaluationSignals
    ) {
        this.jdbcClient = jdbcClient;
        this.catalogRoutes = catalogRoutes;
        this.catalogOutbox = catalogOutbox;
        this.evaluationSignals = evaluationSignals;
    }

    @Transactional
    public void accept(
        String region,
        UUID id,
        ReplicaLossApi.Evidence evidence
    ) {
        if (evidence.revisionId() == null
                || evidence.physicalKey() == null
                || evidence.condition() == null
                || !Set.of(
                    "MISSING_KEY",
                    "LENGTH_MISMATCH",
                    "CHECKSUM_MISMATCH"
                )
                        .contains(evidence.condition())
                || evidence.confirmedAt() == null
                || evidence.firstObservedAt() == null
                || evidence.confirmedAt().isBefore(evidence.firstObservedAt().plusSeconds(10))
                || evidence.confirmedAt().isAfter(Instant.now().plusSeconds(30))) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Two independent confirmations are required"
            );
        }
        var replica =
                jdbcClient
                        .sql(
                                """
                                SELECT r.bucket_id,r.object_key,p.revision_id,p.region_id,p.physical_key FROM object_representation p
                                JOIN object_revision r ON r.id=p.revision_id WHERE p.id=?
                                """)
                        .param(id)
                        .query(
                                (rs, n) ->
                                        new Replica(
                                            rs.getObject(
                                                1,
                                                UUID.class
                                            ),
                                            rs.getString(2),
                                            rs.getObject(
                                                3,
                                                UUID.class
                                            ),
                                            rs.getString(4),
                                            rs.getString(5)
                                        ))
                        .optional();
        if (replica.isEmpty()) return;
        var r = replica.get();
        if (!region.equals(r.region))
            throw new AccessDeniedException("Regional ownership required");
        if (!r.revision.equals(evidence.revisionId())
                || !r.physicalKey.equals(evidence.physicalKey())) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Evidence identifies a different representation"
            );
        }
        var head =
                jdbcClient
                        .sql(
                                "SELECT current_revision_id FROM object_head WHERE bucket_id=? AND"
                                    + " object_key=? FOR UPDATE")
                        .params(
                            r.bucket,
                            r.key
                        )
                        .query(UUID.class)
                        .optional();
        if (head.isEmpty() || !r.revision.equals(head.get())) return;
        if (jdbcClient
                        .sql(
                                "UPDATE object_representation SET state='LOST' WHERE id=? AND"
                                    + " state='READY'")
                        .param(id)
                        .update()
                == 0) return;
        jdbcClient
                .sql("INSERT INTO replica_loss_evidence VALUES (?,?,?,?,?,?)")
                .params(
                    id,
                    r.region,
                    r.revision,
                    evidence.condition(),
                    DemandRepository.time(evidence.firstObservedAt()),
                    DemandRepository.time(evidence.confirmedAt())
                )
                .update();
        jdbcClient
                .sql(
                        "UPDATE object_head SET catalog_revision=catalog_revision+1 WHERE"
                            + " bucket_id=? AND object_key=?")
                .params(
                    r.bucket,
                    r.key
                )
                .update();
        catalogOutbox.enqueue(
            "catalog.events",
            r.bucket + "/" + r.key,
            catalogRoutes.read(
                r.bucket,
                r.key,
                null
            )
        );
        evaluationSignals.lostReplica(
            r.revision,
            EvaluationSignals.id("LOSS/" + id)
        );
    }

    private record Replica(
            UUID bucket, String key, UUID revision, String region, String physicalKey) {}
}
