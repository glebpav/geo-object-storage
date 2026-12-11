package io.geostore.policy.scheduling;

import static io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase.Reason.*;

import static org.assertj.core.api.Assertions.assertThat;

import com.diploma.storagepolicy.application.usecase.revision.CalculateRevisionPolicyUseCase;
import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyInput;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyResult;

import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase;
import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

@EnabledIfEnvironmentVariable(named = "GEO_EXPERIMENT_DIR", matches = ".+")
class PolicyTraceExperiment {
    private static final Instant START = Instant.parse("2026-12-01T00:00:00Z");
    private static final List<String> REGIONS = List.of(
        "A",
        "B",
        "C"
    );
    private static final long BYTES = 64L * 1024 * 1024;
    private final CalculateRevisionPolicyUseCase calculate = new CalculateRevisionPolicyUseCase();
    private final AssessEvaluationTriggerUseCase assess = new AssessEvaluationTriggerUseCase();

    @Test
    void replayTheSameDemandTraceForEveryPolicy() throws Exception {
        var initial = new LinkedHashMap<String, Object>();
        List<RevisionPolicyInput.History> history =
                REGIONS.stream()
                        .map(
                                id ->
                                        new RevisionPolicyInput.History(
                                            id,
                                            id.equals("A") ? 5000 : 0,
                                            50
                                        ))
                        .toList();
        var profile = Map.of(
            "A",
            0d,
            "B",
            100d,
            "C",
            0d
        );
        var coldStart = List.of(copy("C"));
        initial.put(
            "historyBeforeConfigured",
            report(calculate.execute(input(
                coldStart,
                history,
                profile,
                null
            )))
        );
        initial.put(
            "configured",
            report(calculate.execute(input(
                coldStart,
                List.of(),
                profile,
                null
            )))
        );
        initial.put(
            "unknown",
            report(calculate.execute(input(
                coldStart,
                List.of(),
                null,
                null
            )))
        );
        var reports = new LinkedHashMap<String, Object>();
        for (var strategy : List.of(
            "periodic",
            "event",
            "combined",
            "mandatoryOnly"
        )) {
            var flags = EnumSet.noneOf(Reason.class);
            if (strategy.equals("periodic") || strategy.equals("combined")) flags.add(PERIODIC);
            if (strategy.equals("event") || strategy.equals("combined"))
                flags.addAll(EnumSet.of(
                    INTENSITY,
                    GEOGRAPHY,
                    IDLE
                ));
            var config =
                    new Settings(
                        flags,
                        3600,
                        .25,
                        10,
                        .25,
                        .25,
                        20,
                        2,
                        7200,
                        3600,
                        21600,
                        32,
                        2
                    );
            Map<String, Double> baseline = Map.of(
                "A",
                90d,
                "B",
                10d
            );
            Decision previous = new Decision(
                List.of(),
                baseline,
                0,
                0,
                0,
                false,
                START
            );
            Instant accepted = START;
            var initialResult = calculate.execute(input(
                coldStart,
                List.of(),
                baseline,
                null
            ));
            List<RevisionPolicyInput.Copy> actual =
                    initialResult.targets().stream().map(t -> copy(t.region())).toList();
            long bytes = BYTES;
            var events = new ArrayList<Map<String, Object>>();
            var latencies = new ArrayList<Double>();
            var readyTimeline = new ArrayList<Integer>();
            int geographyReaction = -1;
            int minDeficit = 0;
            var trace = new ArrayList<Object>();
            for (int hour = 1; hour <= 48; hour++) {
                Map<String, Long> reads =
                        hour < 14
                                ? Map.of(
                                    "A",
                                    90L,
                                    "B",
                                    10L
                                )
                                : hour < 30
                                        ? Map.of(
                                            "A",
                                            5L,
                                            "B",
                                            95L
                                        )
                                        : hour < 37 ? Map.of() : Map.of(
                                            "A",
                                            30L,
                                            "C",
                                            190L
                                        );
                var at = START.plusSeconds(3600L * hour);
                Set<Reason> facts = Set.of();
                if (hour == 24) {
                    actual = List.of(actual.getLast());
                    facts = Set.of(MISSING_REPLICA);
                }
                int before = actual.size();
                Decision result =
                        assess.execute(
                            config,
                            new Signal(
                                at,
                                facts,
                                accepted,
                                baseline,
                                previous.rates(),
                                previous.intensityStreak(),
                                previous.geographyStreak(),
                                previous.quietSeconds(),
                                previous.notifiedIdle(),
                                previous.windowEnd(),
                                new Window(
                                    at.minusSeconds(3600),
                                    hour != 31,
                                    reads
                                )
                            )
                        );
                previous = result;
                if (!result.reasons().isEmpty()) {
                    long start = System.nanoTime();
                    var plan = calculate.execute(input(
                        actual,
                        List.of(),
                        null,
                        result.rates()
                    ));
                    latencies.add((System.nanoTime() - start) / 1e6);
                    Set<String> existing =
                            new HashSet<>(
                                    actual.stream().map(RevisionPolicyInput.Copy::region).toList());
                    long additions =
                            plan.targets().stream()
                                    .filter(t -> !existing.contains(t.region()))
                                    .count();
                    bytes += additions * BYTES;
                    actual = plan.targets().stream().map(t -> copy(t.region())).toList();
                    if (geographyReaction < 0 && hour >= 14) geographyReaction = hour - 14;
                    baseline = result.rates();
                    accepted = at;
                    events.add(
                            Map.of(
                                "hour",
                                hour,
                                "reasons",
                                result.reasons(),
                                "before",
                                before,
                                "after",
                                actual.size(),
                                "regions",
                                actual.stream().map(RevisionPolicyInput.Copy::region).toList(),
                                "copiedBytes",
                                additions * BYTES
                            ));
                    if (hour == 24) minDeficit = plan.remainingDeficit();
                }
                readyTimeline.add(actual.size());
                trace.add(Map.of(
                    "hour",
                    hour,
                    "reads",
                    reads,
                    "complete",
                    hour != 31
                ));
            }
            assertThat(events.stream().filter(row -> (int) row.get("hour") == 24)).hasSize(1);
            assertThat(minDeficit).isZero();
            Collections.sort(latencies);
            var report = new LinkedHashMap<String, Object>();
            report.put(
                "jobsIncludingFirst",
                1 + events.size()
            );
            report.put(
                "responseHoursToHour14Shift",
                geographyReaction
            );
            report.put(
                "plannedTransferBytes",
                bytes
            );
            report.put(
                "readyAfterSimulatedCompletion",
                readyTimeline
            );
            report.put(
                "events",
                events
            );
            report.put(
                "solverP50Ms",
                quantile(
                    latencies,
                    .5
                )
            );
            report.put(
                "solverP95Ms",
                quantile(
                    latencies,
                    .95
                )
            );
            reports.put(
                strategy,
                report
            );
            if (strategy.equals("periodic")) reports.put(
                "inputTrace",
                trace
            );
        }
        var output = Path.of(System.getenv("GEO_EXPERIMENT_DIR"));
        Files.createDirectories(output);
        new ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValue(
                    output.resolve("policy-trace.json").toFile(),
                    Map.of(
                        "sourceBytes",
                        BYTES,
                        "minimumRegions",
                        2,
                        "maximumRegions",
                        2,
                        "initial",
                        initial,
                        "runs",
                        reports
                    )
                );
    }

    private static double quantile(
        List<Double> numbers,
        double fraction
    ) {
        return numbers.get((int) Math.ceil(numbers.size() * fraction) - 1);
    }

    private static Map<String, Object> report(RevisionPolicyResult plan) {
        return Map.of(
            "source",
            plan.demandSource(),
            "regions",
            plan.targets().stream().map(RevisionPolicyResult.Target::region).toList(),
            "reason",
            plan.reason(),
            "deficit",
            plan.remainingDeficit(),
            "cost",
            plan.cost()
        );
    }

    private static RevisionPolicyInput.Copy copy(String region) {
        return new RevisionPolicyInput.Copy(
            region,
            UUID.nameUUIDFromBytes(("copy/" + region).getBytes(StandardCharsets.UTF_8)),
            "NONE",
            BYTES
        );
    }

    private static RevisionPolicyInput input(
        List<RevisionPolicyInput.Copy> copies,
        List<RevisionPolicyInput.History> history,
        Map<String, Double> configured,
        Map<String, Double> observed
    ) {
        var regions =
                REGIONS.stream()
                        .map(
                                id ->
                                        new RevisionPolicyInput.Region(
                                            id,
                                            true,
                                            true,
                                            2_000_000_000L,
                                            id.equals("A") ? .05 : .02,
                                            .99,
                                            .1
                                        ))
                        .toList();
        var links = new ArrayList<NetworkLink>();
        for (String source : REGIONS)
            for (String dest : REGIONS)
                if (!source.equals(dest)) {
                    links.add(
                            new NetworkLink(
                                source,
                                dest,
                                source.equals("C") || dest.equals("C") ? 90 : 55,
                                .02
                            ));
                }
        return new RevisionPolicyInput(
            BYTES,
            2,
            2,
            regions,
            copies,
            links,
            history,
            configured,
            observed,
            24,
            List.of(new CompressionProfile(
                "NONE",
                1,
                0,
                0,
                0,
                0
            )),
            null,
            35,
            .99
        );
    }
}
