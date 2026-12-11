package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.EvaluationDecisions;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
public class SchedulingCatalog implements EvaluationDecisions {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EvaluationSignals evaluationSignals;
    private final EvaluationJobRegistrar evaluationJobRegistrar;
    private final DemandRepository demandRepository;

    public SchedulingCatalog(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper,
        EvaluationSignals evaluationSignals,
        EvaluationJobRegistrar evaluationJobRegistrar,
        DemandRepository demandRepository
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.evaluationSignals = evaluationSignals;
        this.evaluationJobRegistrar = evaluationJobRegistrar;
        this.demandRepository = demandRepository;
    }

    record Pending(
            UUID id,
            UUID revision,
            String kind,
            Instant at,
            long version,
            JsonNode settings,
            String snapshot) {}

    @Override
    @Transactional
    public List<Envelope> pending() {
        evaluationSignals.advance();
        var requests =
                jdbcClient
                        .sql(
                                """
                                SELECT s.signal_id,s.revision_id,s.kind,s.requested_at,s.config_version,c.settings,s.snapshot
                                FROM evaluation_signal s JOIN scheduler_config c ON c.version=s.config_version
                                WHERE s.status='PENDING' AND NOT EXISTS (
                                    SELECT 1 FROM evaluation_signal older
                                    WHERE older.revision_id=s.revision_id AND older.status='PENDING'
                                      AND (CASE WHEN older.kind='CLOCK' THEN 1 ELSE 0 END,older.requested_at,older.signal_id)
                                        <(CASE WHEN s.kind='CLOCK' THEN 1 ELSE 0 END,s.requested_at,s.signal_id))
                                ORDER BY CASE WHEN s.kind='CLOCK' THEN 1 ELSE 0 END,s.requested_at,s.signal_id
                                LIMIT (SELECT (settings->>'batchSize')::int FROM scheduler_config ORDER BY version DESC LIMIT 1)
                                FOR UPDATE OF s SKIP LOCKED
                                """)
                        .query(
                                (rs, n) ->
                                        new Pending(
                                            rs.getObject(
                                                1,
                                                UUID.class
                                            ),
                                            rs.getObject(
                                                2,
                                                UUID.class
                                            ),
                                            rs.getString(3),
                                            rs.getTimestamp(4).toInstant(),
                                            rs.getLong(5),
                                            objectMapper.readTree(rs.getString(6)),
                                            rs.getString(7)
                                        ))
                        .list();
        List<Envelope> result = new ArrayList<>();
        for (var request : requests) {
            if (request.snapshot != null) {
                result.add(
                        new Envelope(
                            request.id,
                            request.settings,
                            initialProgress((ObjectNode) objectMapper.readTree(request.snapshot))
                        ));
                continue;
            }
            var current =
                    jdbcClient
                            .sql(
                                    """
                                    SELECT v.min_replicas,v.max_replicas,
                                        count(DISTINCT p.region_id) FILTER(WHERE p.state='READY') ready,
                                        count(*) FILTER (WHERE p.state='READY' AND v.allowed_regions IS NOT NULL
                                            AND p.region_id<>ALL(string_to_array(v.allowed_regions,','))) forbidden
                                    FROM object_head h JOIN storage_class_version v ON v.class_id=h.storage_class_id AND v.is_current
                                    LEFT JOIN object_representation p ON p.revision_id=h.current_revision_id
                                    WHERE h.current_revision_id=? GROUP BY v.min_replicas,v.max_replicas,v.allowed_regions
                                    """)
                            .param(request.revision)
                            .query(
                                    (rs, n) ->
                                            new Bounds(
                                                rs.getInt(1),
                                                rs.getInt(2),
                                                rs.getInt(3),
                                                rs.getInt(4)
                                            ))
                            .optional();
            if (current.isEmpty()) {
                jdbcClient
                        .sql(
                                "UPDATE evaluation_signal SET status='STALE',applied_at=now() WHERE"
                                        + " signal_id=?")
                        .param(request.id)
                        .update();
                continue;
            }
            ObjectNode input = snapshot(
                request,
                current.get()
            );
            jdbcClient
                    .sql("UPDATE evaluation_signal SET snapshot=?::jsonb WHERE signal_id=?")
                    .params(
                        input.toString(),
                        request.id
                    )
                    .update();
            result.add(new Envelope(
                request.id,
                request.settings,
                input
            ));
        }
        return List.copyOf(result);
    }

    private record Bounds(int minimum, int maximum, int ready, int forbidden) {}

    private static ObjectNode initialProgress(ObjectNode signal) {
        // Replay old frozen inputs with the same initial counters as a freshly published revision.
        for (String counter : List.of(
            "intensityStreak",
            "geographyStreak",
            "quietSeconds"
        )) {
            if (!signal.hasNonNull(counter)) signal.put(
                counter,
                0
            );
        }
        if (!signal.hasNonNull("notifiedIdle")) signal.put(
            "notifiedIdle",
            false
        );
        return signal;
    }

    private ObjectNode snapshot(
        Pending request,
        Bounds bounds
    ) {
        ObjectNode input = initialProgress(objectMapper.createObjectNode());
        input.put(
            "at",
            request.at.toString()
        );
        var events = input.putArray("events");
        switch (request.kind) {
            case "LOSS" -> {
                if (bounds.ready < bounds.minimum) events.add("MISSING_REPLICA");
            }
            case "CONSTRAINT" ->
                    events.add(
                            bounds.ready < bounds.minimum
                                            || bounds.ready > bounds.maximum
                                            || bounds.forbidden > 0
                                    ? "CONSTRAINT_VIOLATION"
                                    : "ENVIRONMENT");
            case "MANUAL", "ENVIRONMENT" -> events.add(request.kind);
        }
        var accepted =
                jdbcClient
                        .sql(
                                """
                                SELECT j.completed_at,coalesce(nullif(s.decision->'rates','null'::jsonb),
                                    nullif(i.input->'observedReadsPerHour','null'::jsonb),
                                    nullif(i.input->'configuredReadsPerHour','null'::jsonb),'{}'::jsonb) rates
                                FROM evaluation_job j LEFT JOIN evaluation_signal s ON s.signal_id=j.job_id
                                  LEFT JOIN evaluation_snapshot i ON i.job_id=j.job_id
                                WHERE j.revision_id=? AND j.state IN ('ACCEPTED','DEFICIT') AND j.completed_at IS NOT NULL
                                  AND j.completed_at<=?
                                ORDER BY j.completed_at DESC,j.job_id LIMIT 1
                                """)
                        .params(
                            request.revision,
                            DemandRepository.time(request.at)
                        )
                        .query(
                                (rs, n) ->
                                        new Baseline(
                                            rs.getTimestamp(1).toInstant(),
                                            objectMapper.readTree(rs.getString(2))
                                        ))
                        .optional();
        accepted.ifPresent(
                base -> {
                    input.put(
                        "lastSuccess",
                        base.at.toString()
                    );
                    input.set(
                        "acceptedRates",
                        base.rates
                    );
                });
        var progress =
                jdbcClient
                        .sql("SELECT progress FROM evaluation_progress WHERE revision_id=?")
                        .param(request.revision)
                        .query((rs, n) -> objectMapper.readTree(rs.getString(1)))
                        .optional();
        progress.ifPresent(
                previous -> {
                    input.set(
                        "previousRates",
                        previous.get("rates")
                    );
                    input.set(
                        "previousWindowEnd",
                        previous.get("windowEnd")
                    );
                    for (String field :
                            List.of(
                                "intensityStreak",
                                "geographyStreak",
                                "quietSeconds",
                                "notifiedIdle"
                            )) {
                        input.set(
                            field,
                            previous.get(field)
                        );
                    }
                });
        if (request.kind.equals("CLOCK")) {
            Instant first =
                    request.at.minusSeconds(request.settings.path("windowSeconds").asLong());
            var window = input.putObject("window");
            window.put(
                "start",
                first.toString()
            );
            boolean complete = demandRepository.coverage().contains(
                first,
                request.at
            );
            window.put(
                "complete",
                complete
            );
            window.set(
                "reads",
                objectMapper.valueToTree(
                            complete
                                    ? demandRepository.reads(
                                        request.revision,
                                        first,
                                        request.at
                                    )
                                    : Map.of())
            );
        }
        return input;
    }

    private record Baseline(Instant at, JsonNode rates) {}

    @Override
    @Transactional
    public void apply(
        UUID signalId,
        JsonNode decision
    ) {
        var event =
                jdbcClient
                        .sql(
                                """
                                SELECT revision_id,config_version,status,snapshot FROM evaluation_signal WHERE signal_id=? FOR UPDATE
                                """)
                        .param(signalId)
                        .query(
                                (rs, n) ->
                                        new Event(
                                            rs.getObject(
                                                1,
                                                UUID.class
                                            ),
                                            rs.getLong(2),
                                            rs.getString(3),
                                            rs.getString(4)
                                        ))
                        .optional()
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!event.status.equals("PENDING")) return;
        if (event.snapshot == null || !decision.path("reasons").isArray()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Missing evaluated input or reasons"
            );
        }
        var reasons = new ArrayList<String>();
        for (var reason : decision.path("reasons")) {
            if (!Set.of(
                "FIRST_PUBLICATION",
                "MISSING_REPLICA",
                "CONSTRAINT_VIOLATION",
                "MANUAL",
                "INTENSITY",
                "GEOGRAPHY",
                "IDLE",
                "PERIODIC",
                "ENVIRONMENT"
            )
                    .contains(reason.asString())) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid evaluation reason"
                );
            }
            reasons.add(reason.asString());
        }
        boolean current =
                jdbcClient
                        .sql("SELECT EXISTS(SELECT FROM object_head WHERE current_revision_id=?)")
                        .param(event.revision)
                        .query(Boolean.class)
                        .single();
        boolean registered =
                current
                        && !reasons.isEmpty()
                        && evaluationJobRegistrar.register(
                            signalId,
                            event.revision,
                            event.version,
                            reasons
                        );
        if (current) {
            jdbcClient
                    .sql(
                            """
                            INSERT INTO evaluation_progress(revision_id,progress) VALUES (?,?::jsonb)
                            ON CONFLICT(revision_id) DO UPDATE SET progress=excluded.progress
                            """)
                    .params(
                        event.revision,
                        decision.toString()
                    )
                    .update();
        }
        jdbcClient
                .sql(
                        "UPDATE evaluation_signal SET decision=?::jsonb,status=?,applied_at=now()"
                                + " WHERE signal_id=?")
                .params(
                    decision.toString(),
                    registered ? "REGISTERED" : current ? "SKIPPED" : "STALE",
                    signalId
                )
                .update();
    }

    private record Event(UUID revision, long version, String status, String snapshot) {}
}
