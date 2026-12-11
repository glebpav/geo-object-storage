package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.EvaluationRequests;
import io.geostore.control.application.usecase.scheduling.GetEvaluationRequestUseCase;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
public class SchedulerApi {
    private final SchedulingCatalog schedulingCatalog;
    private final EvaluationSignals evaluationSignals;
    private final GetEvaluationRequestUseCase getEvaluationRequestUseCase;
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final Set<String> policyClients;

    public SchedulerApi(
        SchedulingCatalog schedulingCatalog,
        EvaluationSignals evaluationSignals,
        GetEvaluationRequestUseCase getEvaluationRequestUseCase,
        JdbcClient jdbcClient,
        ObjectMapper objectMapper,
        @Value("${POLICY_CLIENT_IDS:00000000-0000-4000-8000-000000000103}")
                    List<String> clients
    ) {
        this.schedulingCatalog = schedulingCatalog;
        this.evaluationSignals = evaluationSignals;
        this.getEvaluationRequestUseCase = getEvaluationRequestUseCase;
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.policyClients = Set.copyOf(clients);
    }

    public record Configuration(long version, JsonNode settings) {}

    public record Change(long expectedVersion, JsonNode settings) {}

    public record Manual(UUID requestId, UUID revisionId, UUID classId, List<UUID> revisionIds) {}

    @GetMapping("/internal/v1/evaluation-signals")
    List<SchedulingCatalog.Envelope> pending(@AuthenticationPrincipal Jwt jwt) {
        service(jwt);
        return schedulingCatalog.pending();
    }

    @PostMapping("/internal/v1/evaluation-signals/{id}/decision")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decision(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestBody JsonNode decision
    ) {
        service(jwt);
        schedulingCatalog.apply(
            id,
            decision
        );
    }

    @PutMapping("/internal/v1/evaluation-slots/{claimId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void claim(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID claimId,
        @RequestParam UUID jobId
    ) {
        service(jwt);
        // A delayed message for closed or nonexistent work is acknowledged by the normal input GET.
        if (!jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT FROM evaluation_job WHERE job_id=? AND state IN"
                            + " ('QUEUED','RUNNING'))")
                .param(jobId)
                .query(Boolean.class)
                .single()) return;
        jdbcClient.sql("SELECT pg_advisory_xact_lock(76001131)").query((rs, n) -> true).single();
        jdbcClient.sql("DELETE FROM evaluation_slot WHERE lease_until<=clock_timestamp()").update();
        if (jdbcClient
                        .sql(
                                """
                                UPDATE evaluation_slot SET lease_until=clock_timestamp()+interval '90 seconds' WHERE claim_id=? AND job_id=?
                                """)
                        .params(
                            claimId,
                            jobId
                        )
                        .update()
                != 0) return;
        int inserted =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO evaluation_slot(claim_id,job_id,lease_until)
                                SELECT ?,?,clock_timestamp()+interval '90 seconds'
                                WHERE (SELECT count(*) FROM evaluation_slot) < (SELECT (settings->>'maxConcurrent')::int
                                    FROM scheduler_config ORDER BY version DESC LIMIT 1) ON CONFLICT DO NOTHING
                                """)
                        .params(
                            claimId,
                            jobId
                        )
                        .update();
        if (inserted == 0)
            throw new ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS,
                "Evaluation budget is occupied"
            );
    }

    @DeleteMapping("/internal/v1/evaluation-slots/{claimId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID claimId
    ) {
        service(jwt);
        jdbcClient.sql("DELETE FROM evaluation_slot WHERE claim_id=?").param(claimId).update();
    }

    @GetMapping("/v1/policy/scheduler")
    Configuration get(@AuthenticationPrincipal Jwt jwt) {
        admin(jwt);
        return configuration();
    }

    @PutMapping("/v1/policy/scheduler")
    @Transactional
    public Configuration put(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody Change change
    ) {
        admin(jwt);
        validate(change.settings);
        return replace(
            jwt,
            change,
            false
        );
    }

    @GetMapping("/v1/policy/model")
    Configuration model(@AuthenticationPrincipal Jwt jwt) {
        admin(jwt);
        return modelVersion();
    }

    @PutMapping("/v1/policy/model")
    @Transactional
    public Configuration model(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody Change change
    ) {
        admin(jwt);
        validateModel(change.settings);
        return replace(
            jwt,
            change,
            true
        );
    }

    private Configuration modelVersion() {
        return jdbcClient
                .sql("SELECT version,model FROM scheduler_config ORDER BY version DESC LIMIT 1")
                .query(
                        (rs, n) ->
                                new Configuration(
                                    rs.getLong(1),
                                    objectMapper.readTree(rs.getString(2))
                                ))
                .single();
    }

    private Configuration replace(
        Jwt jwt,
        Change change,
        boolean model
    ) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(76001132)").query((rs, n) -> true).single();
        var prior = configuration();
        if (prior.version != change.expectedVersion)
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Configuration changed"
            );
        long next = Math.addExact(
            prior.version,
            1
        );
        jdbcClient
                .sql(
                        "INSERT INTO scheduler_config(version,settings,model,author_id) VALUES"
                                + " (?,?::jsonb,?::jsonb,?)")
                .params(
                    next,
                    (model ? prior.settings : change.settings).toString(),
                    (model ? change.settings : modelVersion().settings).toString(),
                    UUID.fromString(jwt.getSubject())
                )
                .update();
        evaluationSignals.environmentChanged(EvaluationSignals.id("CONFIG/" + next));
        return new Configuration(
            next,
            change.settings
        );
    }

    private static void validateModel(JsonNode value) {
        if (value == null || !value.isObject() || !value.path("parameters").isObject()) invalid();
        for (String field :
                List.of(
                    "minHistoryObjectHours",
                    "latencySlaMs",
                    "availabilityRequirement"
                )) {
            if (!nonnegative(value.path(field))) invalid();
        }
        if (value.path("availabilityRequirement").asDouble() > 1) invalid();
        var p = value.path("parameters");
        for (String field :
                List.of(
                    "latencyWeight",
                    "storageWeight",
                    "networkWeight",
                    "syncWeight",
                    "cpuWeight",
                    "migrationWeight",
                    "availabilityWeight",
                    "budgetWeight",
                    "riskCoefficient",
                    "smoothingFactor",
                    "addReplicaThreshold",
                    "deleteReplicaThreshold",
                    "compressionChangeThreshold",
                    "minimumCompressionRatio",
                    "latencyBeta",
                    "storageBeta",
                    "networkBeta",
                    "syncBeta",
                    "cpuBeta",
                    "migrationBeta",
                    "hotK",
                    "hotThreshold"
                )) {
            if (!nonnegative(p.path(field))) invalid();
            if ((field.endsWith("Beta") || field.equals("minimumCompressionRatio"))
                    && p.path(field).asDouble() == 0) invalid();
        }
        if (p.path("smoothingFactor").asDouble() > 1) invalid();
        for (String field :
                List.of(
                    "robustLatencyEnabled",
                    "useAvailabilityPenalty",
                    "useBudgetPenalty"
                )) {
            if (!p.path(field).isBoolean()) invalid();
        }
        if (!p.path("budgetLimit").isNull() && !nonnegative(p.path("budgetLimit"))) invalid();
        if (p.path("useBudgetPenalty").asBoolean() && p.path("budgetLimit").isNull()) invalid();
    }

    private static boolean nonnegative(JsonNode node) {
        return node.isNumber() && Double.isFinite(node.asDouble()) && node.asDouble() >= 0;
    }

    @PostMapping("/v1/evaluation-requests")
    @Transactional
    public EvaluationRequests.Page manual(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody Manual manual
    ) {
        admin(jwt);
        int count =
                (manual.revisionId == null ? 0 : 1)
                        + (manual.classId == null ? 0 : 1)
                        + (manual.revisionIds == null ? 0 : 1);
        if (manual.requestId == null
                || count != 1
                || (manual.revisionIds != null
                        && (manual.revisionIds.isEmpty()
                                || manual.revisionIds.size() > 1000
                                || manual.revisionIds.stream()
                                        .anyMatch(java.util.Objects::isNull)))) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Select one evaluation scope"
            );
        }
        var scope =
                manual.revisionId != null
                        ? Map.of(
                            "revisionId",
                            manual.revisionId
                        )
                        : manual.classId != null
                                ? Map.of(
                                    "classId",
                                    manual.classId
                                )
                                : Map.of(
                                    "revisionIds",
                                    manual.revisionIds.stream().distinct().sorted().toList()
                                );
        evaluationSignals.scan(
            manual.requestId,
            UUID.fromString(jwt.getSubject()),
            scope,
            "MANUAL",
            Instant.now(),
            evaluationSignals.version()
        );
        return result(
            jwt,
            manual.requestId,
            null
        );
    }

    @GetMapping("/v1/evaluation-requests/{id}")
    EvaluationRequests.Page scan(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID id,
        @RequestParam(required = false) UUID after
    ) {
        admin(jwt);
        return result(
            jwt,
            id,
            after
        );
    }

    private EvaluationRequests.Page result(
        Jwt jwt,
        UUID id,
        UUID after
    ) {
        return getEvaluationRequestUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            id,
            after
        ).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private Configuration configuration() {
        return jdbcClient
                .sql("SELECT version,settings FROM scheduler_config ORDER BY version DESC LIMIT 1")
                .query(
                        (rs, n) ->
                                new Configuration(
                                    rs.getLong(1),
                                    objectMapper.readTree(rs.getString(2))
                                ))
                .single();
    }

    private void service(Jwt jwt) {
        if (jwt.getClaimAsString("client_id") == null
                || !policyClients.contains(jwt.getClaimAsString("client_id")))
            throw new AccessDeniedException("Policy service required");
    }

    private void admin(Jwt jwt) {
        if (!jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT FROM system_grant WHERE subject_id=? AND"
                                + " permission_key='MANAGE_POLICY')")
                .param(UUID.fromString(jwt.getSubject()))
                .query(Boolean.class)
                .single()) {
            throw new AccessDeniedException("Policy administration required");
        }
    }

    private static void validate(JsonNode value) {
        if (value == null || !value.isObject() || !value.path("enabled").isArray()) invalid();
        Set<String> flags = new HashSet<>();
        for (var flag : value.get("enabled")) {
            if (!Set.of(
                "INTENSITY",
                "GEOGRAPHY",
                "IDLE",
                "PERIODIC",
                "ENVIRONMENT"
            )
                            .contains(flag.asString(""))
                    || !flags.add(flag.asString())) invalid();
        }
        integer(
            value,
            "windowSeconds",
            1,
            86_400
        );
        integer(
            value,
            "minimumReads",
            1,
            Integer.MAX_VALUE
        );
        integer(
            value,
            "consecutiveWindows",
            1,
            100
        );
        integer(
            value,
            "idleSeconds",
            1,
            31_536_000
        );
        integer(
            value,
            "minimumPauseSeconds",
            0,
            31_536_000
        );
        integer(
            value,
            "reviewSeconds",
            1,
            31_536_000
        );
        integer(
            value,
            "batchSize",
            1,
            1000
        );
        integer(
            value,
            "maxConcurrent",
            1,
            1000
        );
        for (String name :
                List.of(
                    "smoothingFactor",
                    "absoluteRatePerHour",
                    "relativeRate",
                    "shareDelta"
                )) {
            JsonNode number = value.path(name);
            double n = number.asDouble(Double.NaN);
            if (!number.isNumber()
                    || !Double.isFinite(n)
                    || n < 0
                    || ((name.equals("smoothingFactor") || name.equals("shareDelta")) && n > 1))
                invalid();
        }
    }

    private static void integer(
        JsonNode value,
        String field,
        long low,
        long high
    ) {
        var number = value.path(field);
        if (!number.isIntegralNumber()
                || !number.canConvertToLong()
                || number.asLong() < low
                || number.asLong() > high) invalid();
    }

    private static void invalid() {
        throw new ResponseStatusException(
            HttpStatus.BAD_REQUEST,
            "Invalid scheduler settings"
        );
    }
}
