package io.geostore.control.adapter.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

@Repository
public class JdbcEnrollmentCatalog implements EnrollmentCatalog {
    private final JdbcClient jdbcClient;

    public JdbcEnrollmentCatalog(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void requireAccountAdmin(UUID actor) {
        require(
            actor,
            "MANAGE_ACCOUNTS"
        );
    }

    @Override
    public void requireRegionAdmin(UUID actor) {
        require(
            actor,
            "MANAGE_REGIONS"
        );
    }

    private void require(
        UUID actor,
        String permission
    ) {
        var allowed =
                jdbcClient
                        .sql("SELECT 1 FROM system_grant WHERE subject_id=? AND permission_key=?")
                        .params(
                            actor,
                            permission
                        )
                        .query(Integer.class)
                        .optional();
        if (allowed.isEmpty()) throw new Denied();
    }

    @Override
    @Transactional
    public void addRegion(Request request) {
        int created = jdbcClient
                .sql(
                        "INSERT INTO region(id,endpoint,state,membership_revision) VALUES"
                                + " (?,?,'JOINING',1) ON CONFLICT DO NOTHING")
                .params(
                    request.regionId(),
                    request.endpoint().toString()
                )
                .update();
        String endpoint =
                jdbcClient
                        .sql("SELECT endpoint FROM region WHERE id=? FOR UPDATE")
                        .param(request.regionId())
                        .query(String.class)
                        .optional()
                        .orElseThrow(Conflict::new);
        if (!endpoint.equals(request.endpoint().toString())) throw new Conflict();
        if (request.capacity() != null) {
            var capacity = request.capacity();
            jdbcClient
                    .sql(
                            """
                            INSERT INTO model_region_input(region_id,free_bytes,storage_price,availability,cpu_price)
                            VALUES (?,?,?,?,?) ON CONFLICT(region_id) DO NOTHING
                            """)
                    .params(
                        request.regionId(),
                        capacity.freeBytes(),
                        capacity.storageCostPerGb(),
                        capacity.availability(),
                        capacity.cpuCostUnit()
                    )
                    .update();
        }
        if (jdbcClient
                .sql("SELECT 1 FROM model_region_input WHERE region_id=?")
                .param(request.regionId())
                .query(Integer.class)
                .optional()
                .isEmpty()) {
            throw new IllegalArgumentException("A new region requires initial model inputs");
        }
        for (var link : request.links().stream().sorted(Comparator.comparing(PeerLink::peerRegion)).toList()) {
            String peer = link.peerRegion();
            if (request.regionId().equals(peer) || jdbcClient.sql("SELECT id FROM region WHERE id=?")
                    .param(peer).query(String.class).optional().isEmpty()) {
                throw new IllegalArgumentException("Unknown peer region or self-link");
            }
            // Take both directed rows in the same order even when the other endpoint registers the pair.
            boolean outboundFirst = request.regionId().compareTo(peer) < 0;
            String first = outboundFirst ? request.regionId() : peer;
            String second = outboundFirst ? peer : request.regionId();
            addLink(
                first,
                second,
                outboundFirst ? link.outbound() : link.inbound()
            );
            addLink(
                second,
                first,
                outboundFirst ? link.inbound() : link.outbound()
            );
        }
        if (created > 0 || request.instanceName() == null) {
            boolean isolated = jdbcClient.sql("""
                    SELECT EXISTS(SELECT 1 FROM region WHERE id<>:id)
                       AND NOT EXISTS(
                           SELECT 1 FROM model_link outgoing
                           JOIN model_link incoming ON incoming.source=outgoing.destination
                               AND incoming.destination=outgoing.source
                           JOIN region peer ON peer.id=outgoing.destination
                           WHERE outgoing.source=:id AND peer.id<>:id)
                    """).param(
                        "id",
                        request.regionId()
                    ).query(Boolean.class).single();
            if (isolated) throw new IllegalArgumentException("At least one configured peer is required");
        }
    }

    private void addLink(
        String source,
        String destination,
        NetworkEstimate estimate
    ) {
        int inserted = jdbcClient.sql("""
                INSERT INTO model_link(source,destination,latency_ms,transfer_price)
                VALUES (?,?,?,?)
                ON CONFLICT(source,destination) DO NOTHING
                """).params(
                    source,
                    destination,
                    estimate.latencyMs(),
                    estimate.transferCostPerGb()
                ).update();
        if (inserted == 0 && jdbcClient.sql("""
                SELECT 1 FROM model_link
                WHERE source=? AND destination=? AND latency_ms=? AND transfer_price=?
                """).params(
                    source,
                    destination,
                    estimate.latencyMs(),
                    estimate.transferCostPerGb()
                ).query(Integer.class).optional().isEmpty()) {
            throw new Conflict();
        }
    }

    @Override
    @Transactional
    public void begin(Request request) {
        addRegion(request);
        jdbcClient
                .sql(
                        """
                        INSERT INTO region_enrollment(registration_id,region_id,instance_name)
                        VALUES (?,?,?) ON CONFLICT DO NOTHING
                        """)
                .params(
                    request.registrationId(),
                    request.regionId(),
                    request.instanceName()
                )
                .update();
        if (jdbcClient
                .sql(
                        """
                        SELECT 1 FROM region_enrollment
                        WHERE registration_id=? AND region_id=? AND instance_name=?
                        """)
                .params(
                    request.registrationId(),
                    request.regionId(),
                    request.instanceName()
                )
                .query(Integer.class)
                .optional()
                .isEmpty()) throw new Conflict();
    }

    @Override
    @Transactional
    public void bind(
        UUID registrationId,
        UUID subjectId,
        UUID clientId
    ) {
        UUID operation =
                jdbcClient
                        .sql(
                                "SELECT registration_id FROM region_enrollment WHERE"
                                        + " registration_id=? FOR UPDATE")
                        .param(registrationId)
                        .query(UUID.class)
                        .single();
        jdbcClient
                .sql(
                        """
                        INSERT INTO region_instance(id,client_id,region_id)
                        SELECT ?,?,region_id FROM region_enrollment WHERE registration_id=?
                        ON CONFLICT DO NOTHING
                        """)
                .params(
                    subjectId,
                    clientId,
                    operation
                )
                .update();
        int bound =
                jdbcClient
                        .sql(
                                """
                                UPDATE region_enrollment e SET subject_id=i.id
                                FROM region_instance i WHERE e.registration_id=?
                                AND i.id=? AND i.client_id=? AND i.region_id=e.region_id
                                AND (e.subject_id IS NULL OR e.subject_id=i.id)
                                """)
                        .params(
                            operation,
                            subjectId,
                            clientId
                        )
                        .update();
        if (bound != 1) throw new Conflict();
    }

    @Override
    public boolean hasInstance(
        String region,
        UUID clientId
    ) {
        return jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT 1 FROM region_instance WHERE region_id=? AND"
                                + " client_id=?)")
                .params(
                    region,
                    clientId
                )
                .query(Boolean.class)
                .single();
    }

    @Override
    public List<Region> regions() {
        return jdbcClient
                .sql(
                        """
                        SELECT r.id,r.endpoint,r.state,r.membership_revision,i.id AS subject,i.client_id,
                               ARRAY(SELECT ml.destination FROM model_link ml
                                   JOIN model_link back ON back.source=ml.destination AND back.destination=ml.source
                                   JOIN region peer ON peer.id=ml.destination
                                   WHERE ml.source=r.id ORDER BY ml.destination) AS peers
                        FROM region r LEFT JOIN region_instance i ON i.region_id=r.id ORDER BY r.id,i.id
                        """)
                .query(
                        rs -> {
                            var regions = new LinkedHashMap<String, Region>();
                            while (rs.next()) {
                                var id = rs.getString("id");
                                var region = regions.get(id);
                                if (region == null) {
                                    region =
                                            new Region(
                                                id,
                                                rs.getString("endpoint"),
                                                rs.getString("state"),
                                                rs.getLong("membership_revision"),
                                                List.of((String[]) rs.getArray("peers").getArray()),
                                                new ArrayList<>()
                                            );
                                    regions.put(
                                        id,
                                        region
                                    );
                                }
                                var subject = rs.getObject(
                                    "subject",
                                    UUID.class
                                );
                                if (subject != null)
                                    region.instances()
                                            .add(
                                                    new Instance(
                                                        subject,
                                                        rs.getObject(
                                                            "client_id",
                                                            UUID.class
                                                        )
                                                    ));
                            }
                            return List.copyOf(regions.values());
                        });
    }
}
