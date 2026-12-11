package io.geostore.control.adapter.scheduling;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class EvaluationSignals {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public EvaluationSignals(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void changedClass(
        UUID classId,
        UUID requestId
    ) {
        scan(
            requestId,
            null,
            Map.of(
                "classId",
                classId
            ),
            "CONSTRAINT",
            Instant.now(),
            version()
        );
    }

    @Transactional
    public void changedRevision(
        UUID revisionId,
        UUID requestId
    ) {
        signal(
            requestId,
            revisionId,
            "CONSTRAINT",
            Instant.now(),
            version()
        );
    }

    @Transactional
    public void lostReplica(
        UUID revisionId,
        UUID eventId
    ) {
        signal(
            eventId,
            revisionId,
            "LOSS",
            Instant.now(),
            version()
        );
    }

    @Transactional
    public void environmentChanged(UUID changeId) {
        scan(
            changeId,
            null,
            Map.of(),
            "ENVIRONMENT",
            Instant.now(),
            version()
        );
    }

    long version() {
        return jdbcClient
                .sql("SELECT max(version) FROM scheduler_config")
                .query(Long.class)
                .single();
    }

    static UUID id(String input) {
        return UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8));
    }

    void scan(
        UUID requestId,
        UUID actor,
        Object scope,
        String kind,
        Instant at,
        long version
    ) {
        String json = objectMapper.writeValueAsString(scope);
        jdbcClient
                .sql(
                        """
                        INSERT INTO evaluation_scan(request_id,actor_id,scope,kind,scan_at,config_version)
                        VALUES (:id,:actor,:scope::jsonb,:kind,:at,:version) ON CONFLICT(request_id) DO NOTHING
                        """)
                .param(
                    "id",
                    requestId
                )
                .param(
                    "actor",
                    actor,
                    java.sql.Types.OTHER
                )
                .param(
                    "scope",
                    json
                )
                .param(
                    "kind",
                    kind
                )
                .param(
                    "at",
                    DemandRepository.time(at)
                )
                .param(
                    "version",
                    version
                )
                .update();
        boolean matches =
                jdbcClient
                        .sql(
                                """
                                SELECT actor_id IS NOT DISTINCT FROM :actor AND scope=:scope::jsonb AND kind=:kind
                                FROM evaluation_scan WHERE request_id=:id
                                """)
                        .param(
                            "actor",
                            actor,
                            java.sql.Types.OTHER
                        )
                        .param(
                            "scope",
                            json
                        )
                        .param(
                            "kind",
                            kind
                        )
                        .param(
                            "id",
                            requestId
                        )
                        .query(Boolean.class)
                        .single();
        if (!matches)
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Request ID already bound to another evaluation"
            );
    }

    void signal(
        UUID id,
        UUID revision,
        String kind,
        Instant at,
        long version
    ) {
        signal(
            id,
            revision,
            kind,
            at,
            version,
            null
        );
    }

    private void signal(
        UUID id,
        UUID revision,
        String kind,
        Instant at,
        long version,
        UUID requestId
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO evaluation_signal(signal_id,revision_id,kind,config_version,requested_at,scan_request_id)
                        VALUES (?,?,?,?,?,?) ON CONFLICT(signal_id) DO NOTHING
                        """)
                .params(
                    id,
                    revision,
                    kind,
                    version,
                    DemandRepository.time(at),
                    requestId
                )
                .update();
    }

    /** Advance one repeatable page only after its individual signals have been persisted. */
    void advance() {
        if (!jdbcClient
                .sql("SELECT pg_try_advisory_xact_lock(76001130)")
                .query(Boolean.class)
                .single()) return;
        var config =
                jdbcClient
                        .sql(
                                "SELECT version,settings FROM scheduler_config ORDER BY version"
                                        + " DESC LIMIT 1")
                        .query(
                                (rs, n) ->
                                        new Config(
                                            rs.getLong(1),
                                            objectMapper.readTree(rs.getString(2))
                                        ))
                        .single();
        long interval = config.settings.path("windowSeconds").asLong();
        long now = Instant.now().getEpochSecond();
        // Allow routine regional deliveries to cross the closing boundary before treating missing
        // coverage as unknown.
        long aligned = Math.floorDiv(
            now - Math.min(
                15,
                interval
            ),
            interval
        ) * interval;
        Instant end = Instant.ofEpochSecond(aligned);
        jdbcClient
                .sql(
                        """
                        INSERT INTO evaluation_scan_clock(config_version,through_at) VALUES (?,?) ON CONFLICT DO NOTHING
                        """)
                .params(
                    config.version,
                    DemandRepository.time(end.minusSeconds(interval))
                )
                .update();
        Instant last =
                jdbcClient
                        .sql("SELECT through_at FROM evaluation_scan_clock WHERE config_version=?")
                        .param(config.version)
                        .query(OffsetDateTime.class)
                        .single()
                        .toInstant();
        if (last.isBefore(end)) {
            Instant next = last.plusSeconds(interval);
            scan(
                id("CLOCK/" + config.version + "/" + next),
                null,
                Map.of(),
                "CLOCK",
                next,
                config.version
            );
            jdbcClient
                    .sql("UPDATE evaluation_scan_clock SET through_at=? WHERE config_version=?")
                    .params(
                        DemandRepository.time(next),
                        config.version
                    )
                    .update();
        }
        var pending =
                jdbcClient
                        .sql(
                                """
                                SELECT request_id,kind,scan_at,config_version,scope
                                FROM evaluation_scan WHERE NOT complete ORDER BY CASE WHEN kind='CLOCK' THEN 1 ELSE 0 END,scan_at,request_id
                                LIMIT 1 FOR UPDATE
                                """)
                        .query(
                                (rs, n) ->
                                        new Scan(
                                            rs.getObject(
                                                1,
                                                UUID.class
                                            ),
                                            rs.getString(2),
                                            rs.getTimestamp(3).toInstant(),
                                            rs.getLong(4),
                                            objectMapper.readTree(rs.getString(5))
                                        ))
                        .optional();
        if (pending.isEmpty()) return;
        Scan scan = pending.get();
        int limit = config.settings.path("batchSize").asInt();
        List<UUID> revisions =
                jdbcClient
                        .sql(
                                """
                                SELECT h.current_revision_id FROM object_head h CROSS JOIN evaluation_scan s
                                WHERE s.request_id=? AND h.current_revision_id IS NOT NULL
                                  AND (s.cursor_id IS NULL OR h.current_revision_id>s.cursor_id)
                                  AND (s.scope->'classId' IS NULL OR h.storage_class_id=(s.scope->>'classId')::uuid)
                                  AND (s.scope->'revisionId' IS NULL OR h.current_revision_id=(s.scope->>'revisionId')::uuid)
                                  AND (s.scope->'revisionIds' IS NULL OR h.current_revision_id::text IN
                                       (SELECT jsonb_array_elements_text(s.scope->'revisionIds')))
                                ORDER BY h.current_revision_id LIMIT ?
                                """)
                        .params(
                            scan.id,
                            limit
                        )
                        .query(UUID.class)
                        .list();
        for (UUID revision : revisions)
            signal(
                id(scan.id + "/" + revision),
                revision,
                scan.kind,
                scan.at,
                scan.version,
                scan.kind.equals("MANUAL") ? scan.id : null
            );
        jdbcClient
                .sql(
                        "UPDATE evaluation_scan SET"
                                + " complete=:done,cursor_id=coalesce(:cursor,cursor_id) WHERE"
                                + " request_id=:id")
                .param(
                    "done",
                    revisions.size() < limit
                )
                .param(
                    "cursor",
                    revisions.isEmpty() ? null : revisions.getLast(),
                    java.sql.Types.OTHER
                )
                .param(
                    "id",
                    scan.id
                )
                .update();
    }

    private record Config(long version, JsonNode settings) {}

    private record Scan(UUID id, String kind, Instant at, long version, JsonNode scope) {}
}
