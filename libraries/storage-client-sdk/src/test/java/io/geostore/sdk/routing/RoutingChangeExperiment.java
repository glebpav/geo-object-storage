package io.geostore.sdk.routing;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@EnabledIfEnvironmentVariable(named = "GEO_EXPERIMENT_DIR", matches = ".+")
class RoutingChangeExperiment {
    private static final int SHORT = 1024;
    private static final int LARGE = 4 * 1024 * 1024;
    private static final List<String> REGIONS = List.of(
        "A",
        "B"
    );

    record Observation(
            int operation,
            String phase,
            int bytes,
            String region,
            String fastest,
            double elapsedMs) {}

    record Phase(
            String name, String bootstrap, double aMs, double bMs, double aMiBps, double bMiBps) {
        long nanos(
            String region,
            int bytes
        ) {
            double latency = region.equals("A") ? aMs : bMs;
            double rate = region.equals("A") ? aMiBps : bMiBps;
            return Math.round(latency * 1e6 + bytes * 1e9 / (rate * 1024 * 1024));
        }

        String fastest(int size) {
            return nanos(
                "A",
                size
            ) < nanos(
                "B",
                size
            ) ? "A" : "B";
        }
    }

    record Result(List<Observation> operations, long probeBytes, int probeCount) {}

    @Test
    void replaysSizeLoadAndNetworkChangesThroughTheProductionSelector() throws Exception {
        var phases =
                List.of(
                    new Phase(
                        "initial",
                        "A",
                        5,
                        65,
                        4,
                        32
                    ),
                    new Phase(
                        "B overloaded",
                        "A",
                        5,
                        65,
                        4,
                        .5
                    ),
                    new Phase(
                        "new network",
                        "B",
                        20,
                        8,
                        32,
                        2
                    )
                );
        var active = run(
            true,
            phases
        );
        var passive = run(
            false,
            phases
        );
        for (var phase : phases) {
            var end =
                    active.operations().stream()
                            .filter(o -> o.phase().equals(phase.name()))
                            .toList()
                            .reversed();
            for (var size : List.of(
                SHORT,
                LARGE
            )) {
                var last = end.stream().filter(o -> o.bytes() == size).findFirst().orElseThrow();
                assertEquals(
                    last.fastest(),
                    last.region(),
                    phase.name()
                );
            }
        }
        assertEquals(
            "B",
            active.operations().get(48).region()
        ); // reset to the new bootstrap
        assertEquals(
            0,
            passive.probeCount()
        );
        assertTrue(active.probeBytes() > 0);
        var root = Path.of(System.getenv("GEO_EXPERIMENT_DIR"));
        Files.createDirectories(root);
        new ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValue(
                    root.resolve("sdk-network-changes.json").toFile(),
                    Map.of(
                        "phases",
                        phases,
                        "operationsPerPhase",
                        24,
                        "shortBytes",
                        SHORT,
                        "largeBytes",
                        LARGE,
                        "budgetPerMinute",
                        393216,
                        "active",
                        active,
                        "passive",
                        passive
                    )
                );
    }

    private Result run(
        boolean active,
        List<Phase> phases
    ) {
        var clock = new AtomicLong();
        var probes = new ArrayList<Integer>();
        var rows = new ArrayList<Observation>();
        var executor = new InlineExecutor();
        try (var selector = new RegionSelector(
            clock::get,
            executor
        )) {
            selector.configure(
                Duration.ofMinutes(3),
                Duration.ofMillis(1),
                131072,
                active ? 393216 : 0,
                Duration.ofMinutes(1)
            );
            for (var phase : phases) {
                if (phase.name().equals("new network")) selector.networkChanged();
                for (int i = 0; i < 24; i++) {
                    int size = i % 2 == 0 ? SHORT : LARGE;
                    var choice = selector.chooseUpload(
                        REGIONS,
                        phase.bootstrap(),
                        size
                    );
                    long elapsed = phase.nanos(
                        choice,
                        size
                    );
                    try (var measurement =
                            selector.begin(
                                RegionSelector.Direction.UPLOAD,
                                choice
                            )) {
                        clock.addAndGet(elapsed);
                        measurement.succeeded(size);
                    }
                    rows.add(
                            new Observation(
                                i + 1,
                                phase.name(),
                                size,
                                choice,
                                phase.fastest(size),
                                elapsed / 1e6
                            ));
                    selector.probeAfterTransfer(
                        REGIONS,
                        (region, bytes) -> {
                                probes.add(bytes);
                                clock.addAndGet(phase.nanos(
                                    region,
                                    bytes
                                ));
                            }
                    );
                    clock.addAndGet(1_000_000_000L);
                }
            }
        }
        return new Result(
            rows,
            probes.stream().mapToLong(Integer::longValue).sum(),
            probes.size()
        );
    }

    // Runs background tasks at known boundaries of the virtual clock, independent of CPU
    // scheduling.
    private static class InlineExecutor extends AbstractExecutorService {
        private boolean closed;

        public void execute(Runnable work) {
            work.run();
        }

        public void shutdown() {
            closed = true;
        }

        public List<Runnable> shutdownNow() {
            closed = true;
            return List.of();
        }

        public boolean isShutdown() {
            return closed;
        }

        public boolean isTerminated() {
            return closed;
        }

        public boolean awaitTermination(
            long timeout,
            TimeUnit unit
        ) {
            return closed;
        }
    }
}
