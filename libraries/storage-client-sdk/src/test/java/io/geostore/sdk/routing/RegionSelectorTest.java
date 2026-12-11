package io.geostore.sdk.routing;

import static io.geostore.sdk.routing.RegionSelector.Direction.DOWNLOAD;
import static io.geostore.sdk.routing.RegionSelector.Direction.UPLOAD;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

class RegionSelectorTest {
    private final AtomicLong nanos = new AtomicLong();
    private final ManualTasks tasks = new ManualTasks();
    private final RegionSelector selector = new RegionSelector(
        nanos::get,
        tasks
    );
    private final List<String> regions = List.of(
        "A",
        "B"
    );

    @Test
    void predictsTimeFromCompletedUploadsAndKeepsDownloadMeasurementsIndependent() {
        selector.configure(
            Duration.ofMinutes(5),
            Duration.ofMinutes(1),
            65536
        );
        assertEquals(
            "B",
            selector.chooseUpload(
                regions,
                "B",
                100
            )
        );
        assertEquals(
            0,
            tasks.pending.size()
        );
        upload(
            "A",
            0,
            20
        );
        upload(
            "B",
            0,
            80
        );
        upload(
            "A",
            1_000_000,
            220
        );
        upload(
            "B",
            1_000_000,
            120
        );
        assertEquals(
            "B",
            selector.chooseUpload(
                regions,
                "B",
                100
            )
        );
        tasks.drain();
        assertEquals(
            "A",
            selector.chooseUpload(
                regions,
                "B",
                100
            )
        );
        assertEquals(
            "B",
            selector.chooseUpload(
                regions,
                "A",
                100_000_000
            )
        );
        assertEquals(
            "A",
            selector.chooseUpload(
                regions,
                "A",
                -1
            )
        );
        assertEquals(
            "B",
            selector.chooseDownload(
                Map.of(
                    "A",
                    75L,
                    "B",
                    75L
                ),
                List.of(
                    "B",
                    "A"
                )
            )
        );
    }

    @Test
    void usesEncodedSizeForDownloadAndInvalidatesOnNetworkChangeOrExpiry() {
        selector.configure(
            Duration.ofMinutes(5),
            Duration.ofMinutes(1),
            65536
        );
        download(
            "A",
            1_000_000,
            20,
            50
        );
        download(
            "B",
            1_000_000,
            80,
            100
        );
        tasks.drain();
        var sizes = Map.of(
            "A",
            100_000_000L,
            "B",
            25_000_000L
        );
        assertEquals(
            "B",
            selector.chooseDownload(
                sizes,
                regions
            )
        );
        var obsolete = selector.begin(
            DOWNLOAD,
            "B"
        );
        selector.networkChanged();
        obsolete.firstByte();
        advance(10);
        obsolete.succeeded(100_000);
        tasks.drain();
        assertEquals(
            "A",
            selector.chooseDownload(
                sizes,
                regions
            )
        );
        download(
            "A",
            1_000_000,
            20,
            50
        );
        download(
            "B",
            1_000_000,
            80,
            100
        );
        tasks.drain();
        advance(300_001);
        assertEquals(
            "A",
            selector.chooseDownload(
                sizes,
                regions
            )
        );
    }

    @Test
    void probeBudgetIsGlobalAndBusyClientDoesNotStartProbes() {
        selector.configure(
            Duration.ofMinutes(5),
            Duration.ofMinutes(1),
            65536
        );
        var payloads = new ArrayList<Integer>();
        RegionSelector.Probe probe =
                (region, bytes) -> {
                    payloads.add(bytes);
                    advance(bytes == 0 ? 20 : 150);
                };
        selector.probeAfterTransfer(
            regions,
            probe
        );
        selector.probeAfterTransfer(
            regions,
            probe
        );
        try (var ignored = selector.begin(
            UPLOAD,
            "A"
        )) {
            tasks.drain();
            assertEquals(
                List.of(),
                payloads
            );
        }
        for (int i = 0; i < 4; i++) {
            selector.probeAfterTransfer(
                regions,
                probe
            );
            tasks.drain();
            selector.probeAfterTransfer(
                regions,
                probe
            );
            tasks.drain();
            advance(60_001);
        }
        assertEquals(
            List.of(
                0,
                0,
                65536,
                65536
            ),
            payloads
        );
        selector.close();
        assertThrows(
            IllegalStateException.class,
            () -> selector.begin(
                UPLOAD,
                "A"
            )
        );
    }

    @Test
    void byteBudgetAppliesAcrossRegionsAndConfigurationRefresh() {
        var observed = new ArrayList<Integer>();
        RegionSelector.Probe probe =
                (r, bytes) -> {
                    observed.add(bytes);
                    advance(bytes == 0 ? 10 : 60);
                };
        for (int i = 0; i < 6; i++) {
            selector.configure(
                Duration.ofHours(1),
                Duration.ofSeconds(1),
                65536,
                65536,
                Duration.ofMinutes(1)
            );
            selector.probeAfterTransfer(
                regions,
                probe
            );
            tasks.drain();
            advance(1100);
        }
        assertEquals(
            List.of(
                0,
                0,
                65536
            ),
            observed
        );
        advance(60_000);
        selector.probeAfterTransfer(
            regions,
            probe
        );
        tasks.drain();
        assertEquals(
            List.of(
                0,
                0,
                65536,
                65536
            ),
            observed
        );
    }

    private void upload(
        String region,
        long bytes,
        int totalMs
    ) {
        var transfer = selector.begin(
            UPLOAD,
            region
        );
        advance(totalMs);
        transfer.succeeded(bytes);
    }

    private void download(
        String region,
        long bytes,
        int delay,
        int bodyMs
    ) {
        var transfer = selector.begin(
            DOWNLOAD,
            region
        );
        advance(delay);
        transfer.firstByte();
        advance(bodyMs);
        transfer.succeeded(bytes);
    }

    private void advance(long millis) {
        nanos.addAndGet(Duration.ofMillis(millis).toNanos());
    }

    private static final class ManualTasks extends AbstractExecutorService {
        private final List<Runnable> pending = new ArrayList<>();
        private boolean stopped;

        void drain() {
            while (!pending.isEmpty()) {
                pending.removeFirst().run();
            }
        }

        @Override
        public void execute(Runnable command) {
            pending.add(command);
        }

        @Override
        public void shutdown() {
            stopped = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            stopped = true;
            return List.copyOf(pending);
        }

        @Override
        public boolean isShutdown() {
            return stopped;
        }

        @Override
        public boolean isTerminated() {
            return stopped;
        }

        @Override
        public boolean awaitTermination(
            long timeout,
            TimeUnit unit
        ) {
            return stopped;
        }
    }
}
