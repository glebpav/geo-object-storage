package io.geostore.sdk.routing;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Per-client measurements for the current network. All times are monotonic. */
public final class RegionSelector implements AutoCloseable {
    public enum Direction {
        UPLOAD,
        DOWNLOAD
    }

    @FunctionalInterface
    public interface Probe {
        void write(
            String region,
            int bytes
        ) throws Exception;
    }

    private static final int SMALL_BODY = 4096;
    private static final int MAX_PROBE_BYTES = 1 << 20;
    private static final double NS_PER_SECOND = 1_000_000_000d;
    private final LongSupplier longSupplier;
    private final ExecutorService executorService;
    private final Map<Key, Estimate> estimates = new HashMap<>();
    private long generation;
    private long freshnessNanos;
    private long pauseNanos;
    private int probeBytes;
    private long budgetBytes;
    private long budgetNanos;
    private long chargedBytes;
    private long budgetStart;
    private boolean budgetStarted;
    private boolean closed;
    private int transfers;
    private boolean probeScheduled;
    private boolean hasProbed;
    private long lastProbe;
    private int probeCursor;

    public RegionSelector() {
        this(
            System::nanoTime,
            new ThreadPoolExecutor(
                1,
                1,
                0,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256),
                Thread.ofPlatform().daemon().name("storage-sdk-metrics").factory(),
                new ThreadPoolExecutor.AbortPolicy()
            )
        );
    }

    RegionSelector(
        LongSupplier longSupplier,
        ExecutorService executorService
    ) {
        this.longSupplier = longSupplier;
        this.executorService = executorService;
    }

    public synchronized void configure(
        Duration freshness,
        Duration minPause,
        int probeBytes
    ) {
        configure(
            freshness,
            minPause,
            probeBytes,
            Long.MAX_VALUE,
            Duration.ofHours(1)
        );
    }

    public synchronized void configure(
        Duration freshness,
        Duration minPause,
        int probeBytes,
        long budgetBytes,
        Duration budgetWindow
    ) {
        if (freshness.isNegative()
                || freshness.isZero()
                || minPause.isNegative()
                || minPause.isZero()
                || probeBytes < 0
                || probeBytes > MAX_PROBE_BYTES
                || budgetBytes < 0
                || budgetWindow.isZero()
                || budgetWindow.isNegative()) {
            throw new IllegalArgumentException(
                    "Invalid measurement lifetime, probe pause or probe size");
        }
        this.freshnessNanos = freshness.toNanos();
        this.pauseNanos = minPause.toNanos();
        this.probeBytes = probeBytes;
        this.budgetBytes = budgetBytes;
        this.budgetNanos = budgetWindow.toNanos();
    }

    public synchronized String chooseUpload(
        List<String> eligibleRegions,
        String recommendedRegion,
        long sizeBytes
    ) {
        if (eligibleRegions.isEmpty()) {
            throw new IllegalStateException("No authorized writable region");
        }
        String best =
                eligibleRegions.contains(recommendedRegion)
                        ? recommendedRegion
                        : eligibleRegions.getFirst();
        if (sizeBytes < 0) {
            return best;
        }
        long now = longSupplier.getAsLong();
        double lowest = predict(
            best,
            Direction.UPLOAD,
            sizeBytes,
            now
        );
        for (String region : eligibleRegions) {
            double prediction = predict(
                region,
                Direction.UPLOAD,
                sizeBytes,
                now
            );
            if (prediction < lowest) {
                best = region;
                lowest = prediction;
            }
        }
        return best;
    }

    public synchronized String chooseDownload(
        Map<String, Long> encodedSizes,
        List<String> orderedRegions
    ) {
        if (encodedSizes.isEmpty()) {
            throw new IllegalStateException("No ready copy in route");
        }
        String best =
                orderedRegions.stream()
                        .filter(encodedSizes::containsKey)
                        .findFirst()
                        .orElseGet(
                                () ->
                                        encodedSizes.keySet().stream()
                                                .sorted()
                                                .findFirst()
                                                .orElseThrow());
        long now = longSupplier.getAsLong();
        double lowest = predict(
            best,
            Direction.DOWNLOAD,
            encodedSizes.get(best),
            now
        );
        for (var entry : new java.util.TreeMap<>(encodedSizes).entrySet()) {
            double prediction = predict(
                entry.getKey(),
                Direction.DOWNLOAD,
                entry.getValue(),
                now
            );
            if (prediction < lowest) {
                best = entry.getKey();
                lowest = prediction;
            }
        }
        return best;
    }

    private double predict(
        String region,
        Direction direction,
        long bytes,
        long now
    ) {
        Estimate estimate = estimates.get(new Key(
            region,
            direction
        ));
        if (bytes < 0
                || estimate == null
                || !fresh(
                    estimate.latency,
                    now
                )
                || !fresh(
                    estimate.rate,
                    now
                )) {
            return Double.POSITIVE_INFINITY;
        }
        return estimate.latency.value + bytes / estimate.rate.value;
    }

    private boolean fresh(
        Measurement measurement,
        long now
    ) {
        return measurement != null && now - measurement.at < freshnessNanos;
    }

    public synchronized Transfer begin(
        Direction direction,
        String region
    ) {
        if (closed) {
            throw new IllegalStateException("Region selector is closed");
        }
        transfers++;
        return new Transfer(
            new Key(
                Objects.requireNonNull(region),
                Objects.requireNonNull(direction)
            ),
            generation
        );
    }

    public final class Transfer implements AutoCloseable {
        private final Key key;
        private final long networkGeneration;
        private final long started = longSupplier.getAsLong();
        private Long firstByte;
        private boolean finished;

        private Transfer(
            Key key,
            long networkGeneration
        ) {
            this.key = key;
            this.networkGeneration = networkGeneration;
        }

        public synchronized void firstByte() {
            if (firstByte == null) {
                firstByte = longSupplier.getAsLong();
            }
        }

        public synchronized void succeeded(long wireBytes) {
            if (wireBytes < 0) {
                throw new IllegalArgumentException("Negative transfer size");
            }
            finish(wireBytes);
        }

        @Override
        public synchronized void close() {
            finish(-1);
        }

        private void finish(long wireBytes) {
            if (finished) {
                return;
            }
            finished = true;
            long end = longSupplier.getAsLong();
            Long first = firstByte;
            synchronized (RegionSelector.this) {
                transfers--;
                if (wireBytes >= 0 && !closed && generation == networkGeneration) {
                    submit(
                            () ->
                                    observe(
                                        key,
                                        networkGeneration,
                                        started,
                                        first,
                                        end,
                                        wireBytes,
                                        wireBytes <= SMALL_BODY
                                    ));
                }
            }
        }
    }

    private synchronized void observe(
        Key key,
        long networkGeneration,
        long started,
        Long first,
        long end,
        long bytes,
        boolean latencySample
    ) {
        if (generation != networkGeneration || closed || end <= started) {
            return;
        }
        var estimate = estimates.computeIfAbsent(
            key,
            unused -> new Estimate()
        );
        if (key.direction == Direction.DOWNLOAD) {
            if (first == null || first < started || first > end) {
                return;
            }
            estimate.latency = update(
                estimate.latency,
                (first - started) / NS_PER_SECOND,
                end
            );
            if (end > first && bytes > 0) {
                estimate.rate = update(
                    estimate.rate,
                    bytes * NS_PER_SECOND / (end - first),
                    end
                );
            }
        } else if (latencySample) {
            estimate.latency = update(
                estimate.latency,
                (end - started) / NS_PER_SECOND,
                end
            );
        } else if (fresh(
            estimate.latency,
            end
        )) {
            double duration = (end - started) / NS_PER_SECOND - estimate.latency.value;
            if (duration >= 0.001) {
                estimate.rate = update(
                    estimate.rate,
                    bytes / duration,
                    end
                );
            }
        }
    }

    private Measurement update(
        Measurement old,
        double value,
        long now
    ) {
        if (old != null && now < old.at) {
            return old;
        }
        return new Measurement(
            fresh(
                old,
                now
            ) ? 0.7 * old.value + 0.3 * value : value,
            now
        );
    }

    /** Call after a workload transfer; idle clients create no background traffic. */
    public synchronized void probeAfterTransfer(
        List<String> eligible,
        Probe probe
    ) {
        if (closed
                || transfers != 0
                || probeScheduled
                || probeBytes == 0
                || budgetBytes == 0
                || eligible.isEmpty()) {
            return;
        }
        long now = longSupplier.getAsLong();
        if (hasProbed && now - lastProbe < pauseNanos) {
            return;
        }
        for (int i = 0; i < eligible.size(); i++) {
            int index = Math.floorMod(
                probeCursor + i,
                eligible.size()
            );
            var key = new Key(
                eligible.get(index),
                Direction.UPLOAD
            );
            var estimate = estimates.get(key);
            boolean needsLatency = estimate == null || !fresh(
                estimate.latency,
                now
            );
            if (needsLatency || !fresh(
                estimate.rate,
                now
            )) {
                long network = generation;
                int bytes = needsLatency ? 0 : (int) Math.min(
                    probeBytes,
                    budgetBytes
                );
                if (budgetStarted
                        && now - budgetStart < budgetNanos
                        && bytes > budgetBytes - chargedBytes) {
                    continue;
                }
                probeCursor = (index + 1) % eligible.size();
                probeScheduled = true;
                if (!submit(() -> runProbe(
                    key,
                    network,
                    bytes,
                    probe
                ))) {
                    probeScheduled = false;
                }
                return;
            }
        }
    }

    private void runProbe(
        Key key,
        long network,
        int bytes,
        Probe probe
    ) {
        long start;
        try {
            synchronized (this) {
                if (closed || network != generation || transfers != 0) {
                    return;
                }
                start = longSupplier.getAsLong();
                if (!budgetStarted || start - budgetStart >= budgetNanos) {
                    budgetStarted = true;
                    budgetStart = start;
                    chargedBytes = 0;
                }
                if (bytes > budgetBytes - chargedBytes || bytes > probeBytes || budgetBytes == 0)
                    return;
                hasProbed = true;
                chargedBytes += bytes;
                lastProbe = start;
            }
            probe.write(
                key.region,
                bytes
            );
            observe(
                key,
                network,
                start,
                null,
                longSupplier.getAsLong(),
                bytes,
                bytes == 0
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // A failed probe consumes its budget and contributes no timing observation.
        } finally {
            synchronized (this) {
                probeScheduled = false;
            }
        }
    }

    private boolean submit(Runnable work) {
        try {
            executorService.execute(work);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    public synchronized void networkChanged() {
        generation++;
        estimates.clear();
        probeCursor = 0;
    }

    @Override
    public synchronized void close() {
        closed = true;
        executorService.shutdownNow();
    }

    private record Key(String region, Direction direction) {}

    private static final class Estimate {
        Measurement latency;
        Measurement rate;
    }

    private record Measurement(double value, long at) {}
}
