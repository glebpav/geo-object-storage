package io.geostore.policy.application.usecase.scheduling;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Evaluate one durable event against the profile recorded by the last accepted calculation. */
public final class AssessEvaluationTriggerUseCase {
    public enum Reason {
        FIRST_PUBLICATION,
        MISSING_REPLICA,
        CONSTRAINT_VIOLATION,
        MANUAL,
        INTENSITY,
        GEOGRAPHY,
        IDLE,
        PERIODIC,
        ENVIRONMENT
    }

    public record Settings(
            Set<Reason> enabled,
            long windowSeconds,
            double smoothingFactor,
            double absoluteRatePerHour,
            double relativeRate,
            double shareDelta,
            int minimumReads,
            int consecutiveWindows,
            long idleSeconds,
            long minimumPauseSeconds,
            long reviewSeconds,
            int batchSize,
            int maxConcurrent) {
        public Settings {
            enabled = Set.copyOf(enabled);
            if (windowSeconds < 1
                    || windowSeconds > 86400
                    || !fraction(smoothingFactor)
                    || !Double.isFinite(absoluteRatePerHour)
                    || absoluteRatePerHour < 0
                    || !Double.isFinite(relativeRate)
                    || relativeRate < 0
                    || !fraction(shareDelta)
                    || minimumReads < 1
                    || consecutiveWindows < 1
                    || consecutiveWindows > 100
                    || idleSeconds < 1
                    || minimumPauseSeconds < 0
                    || reviewSeconds < 1
                    || batchSize < 1
                    || batchSize > 1000
                    || maxConcurrent < 1
                    || maxConcurrent > 1000) {
                throw new IllegalArgumentException("Invalid scheduling policy");
            }
        }

        private static boolean fraction(double value) {
            return Double.isFinite(value) && value >= 0 && value <= 1;
        }
    }

    /** Missing coverage is represented explicitly even when some origins reported reads. */
    public record Window(
        Instant start,
        boolean complete,
        Map<String, Long> reads
    ) {
        public Window {
            reads = Map.copyOf(reads);
            if (reads.values().stream().anyMatch(n -> n < 0)) {
                throw new IllegalArgumentException("Negative demand");
            }
        }
    }

    public record Signal(
            Instant at,
            Set<Reason> events,
            Instant lastSuccess,
            Map<String, Double> acceptedRates,
            Map<String, Double> previousRates,
            int intensityStreak,
            int geographyStreak,
            long quietSeconds,
            boolean notifiedIdle,
            Instant previousWindowEnd,
            Window window) {
        public Signal {
            Objects.requireNonNull(at);
            events = Set.copyOf(events);
            acceptedRates = acceptedRates == null ? null : Map.copyOf(acceptedRates);
            previousRates = previousRates == null ? null : Map.copyOf(previousRates);
        }
    }

    /**
     * Persist progress even if no job is requested so later windows can prove a sustained change.
     */
    public record Decision(
            List<Reason> reasons,
            Map<String, Double> rates,
            int intensityStreak,
            int geographyStreak,
            long quietSeconds,
            boolean notifiedIdle,
            Instant windowEnd) {}

    public Decision execute(
        Settings settings,
        Signal signal
    ) {
        var reasons = EnumSet.noneOf(Reason.class);
        for (Reason reason : signal.events) {
            if (reason == Reason.FIRST_PUBLICATION
                    || reason == Reason.MISSING_REPLICA
                    || reason == Reason.CONSTRAINT_VIOLATION
                    || reason == Reason.MANUAL) {
                reasons.add(reason);
            }
        }
        boolean eligible =
                signal.lastSuccess == null
                        || !signal.at.isBefore(
                                signal.lastSuccess.plusSeconds(settings.minimumPauseSeconds));
        if ((eligible || !reasons.isEmpty())
                && settings.enabled.contains(Reason.ENVIRONMENT)
                && signal.events.contains(Reason.ENVIRONMENT)) {
            reasons.add(Reason.ENVIRONMENT);
        }
        if ((eligible || !reasons.isEmpty())
                && settings.enabled.contains(Reason.PERIODIC)
                && signal.lastSuccess != null
                && !signal.at.isBefore(signal.lastSuccess.plusSeconds(settings.reviewSeconds))) {
            reasons.add(Reason.PERIODIC);
        }
        Window window = signal.window;
        if (window == null
                || (signal.previousWindowEnd != null
                        && window.start.isBefore(signal.previousWindowEnd))) {
            return new Decision(
                List.copyOf(reasons),
                signal.previousRates,
                signal.intensityStreak,
                signal.geographyStreak,
                signal.quietSeconds,
                signal.notifiedIdle,
                signal.previousWindowEnd
            );
        }
        var end = window.start.plusSeconds(settings.windowSeconds);
        if (end.isAfter(signal.at)) {
            throw new IllegalArgumentException("Demand window is still open");
        }
        if (!window.complete) {
            return new Decision(
                List.copyOf(reasons),
                null,
                0,
                0,
                0,
                signal.notifiedIdle,
                end
            );
        }
        boolean continuous = window.start.equals(signal.previousWindowEnd);
        long reads = window.reads.values().stream().reduce(
            0L,
            Math::addExact
        );
        long quiet =
                reads == 0
                        ? Math.addExact(
                            continuous ? signal.quietSeconds : 0,
                            settings.windowSeconds
                        )
                        : 0;
        boolean notified = reads == 0 && signal.notifiedIdle;
        Map<String, Double> rates =
                smooth(
                    window.reads,
                    continuous ? signal.previousRates : null,
                    settings
                );
        int intensity = 0;
        int geography = 0;
        if (signal.acceptedRates != null) {
            var base =
                    signal.acceptedRates.values().stream().mapToDouble(Double::doubleValue).sum();
            var current = rates.values().stream().mapToDouble(Double::doubleValue).sum();
            double delta = Math.abs(current - base);
            if (delta > 0
                    && delta >= settings.absoluteRatePerHour
                    && (base == 0 || delta / base >= settings.relativeRate)) {
                intensity =
                        Math.min(
                            settings.consecutiveWindows,
                            1 + (continuous ? signal.intensityStreak : 0)
                        );
            }
            if (base > 0
                    && current > 0
                    && reads >= settings.minimumReads
                    && shifted(
                        signal.acceptedRates,
                        rates,
                        base,
                        current,
                        settings.shareDelta
                    )) {
                geography =
                        Math.min(
                            settings.consecutiveWindows,
                            1 + (continuous ? signal.geographyStreak : 0)
                        );
            }
        }
        if (eligible || !reasons.isEmpty()) {
            if (settings.enabled.contains(Reason.INTENSITY)
                    && intensity >= settings.consecutiveWindows) {
                reasons.add(Reason.INTENSITY);
            }
            if (settings.enabled.contains(Reason.GEOGRAPHY)
                    && geography >= settings.consecutiveWindows) {
                reasons.add(Reason.GEOGRAPHY);
            }
            if (settings.enabled.contains(Reason.IDLE)
                    && !notified
                    && quiet >= settings.idleSeconds) {
                reasons.add(Reason.IDLE);
                notified = true;
            }
        }
        return new Decision(
            List.copyOf(reasons),
            rates,
            intensity,
            geography,
            quiet,
            notified,
            end
        );
    }

    private static Map<String, Double> smooth(
        Map<String, Long> counts,
        Map<String, Double> prior,
        Settings settings
    ) {
        Map<String, Double> result = new TreeMap<>();
        if (prior != null) {
            prior.forEach((region, value) -> result.put(
                region,
                value * settings.smoothingFactor
            ));
        }
        double weight = prior == null ? 1 : 1 - settings.smoothingFactor;
        counts.forEach(
                (region, count) ->
                        result.merge(
                            region,
                            weight * count * 3600d / settings.windowSeconds,
                            Double::sum
                        ));
        return Map.copyOf(result);
    }

    private static boolean shifted(
        Map<String, Double> baseline,
        Map<String, Double> current,
        double baseTotal,
        double total,
        double threshold
    ) {
        var origins = new java.util.HashSet<>(baseline.keySet());
        origins.addAll(current.keySet());
        for (String region : origins) {
            double delta =
                    Math.abs(
                            baseline.getOrDefault(
                                region,
                                0d
                            ) / baseTotal
                                    - current.getOrDefault(
                                        region,
                                        0d
                                    ) / total);
            if (delta > 0 && delta >= threshold) {
                return true;
            }
        }
        return false;
    }
}
