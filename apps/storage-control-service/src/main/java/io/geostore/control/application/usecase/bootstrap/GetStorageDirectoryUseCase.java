package io.geostore.control.application.usecase.bootstrap;

import io.geostore.control.application.boundary.RegionDirectory;
import io.geostore.control.application.boundary.RegionDirectory.Region;
import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;

import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class GetStorageDirectoryUseCase {
    public static final class NoServingRegions extends RuntimeException {}

    public record Bootstrap(
            List<Region> regions,
            String recommendedRegion,
            String fallbackRegion,
            long freshnessMs,
            long minProbePauseMs,
            int probeBytes,
            long probeBudgetBytes,
            long budgetWindowMs,
            long routingVersion) {}

    private final RegionDirectory regionDirectory;
    private final ConsoleConfiguration consoleConfiguration;

    public GetStorageDirectoryUseCase(
        RegionDirectory regionDirectory,
        ConsoleConfiguration consoleConfiguration
    ) {
        this.regionDirectory = regionDirectory;
        this.consoleConfiguration = consoleConfiguration;
    }

    public Bootstrap execute(
        List<String> matchingRegions,
        String regionHint
    ) {
        var regions = regionDirectory.servingRegions();
        if (regions.isEmpty()) {
            throw new NoServingRegions();
        }
        List<String> ids = regions.stream().map(Region::id).toList();
        var routing = consoleConfiguration.currentRouting();
        String backup =
                ids.contains(routing.fallbackRegion()) ? routing.fallbackRegion() : ids.getFirst();
        String selected =
                matchingRegions.stream()
                        .filter(ids::contains)
                        .findFirst()
                        .orElse(
                                regionHint != null && ids.contains(regionHint)
                                        ? regionHint
                                        : backup);
        return new Bootstrap(
            regions,
            selected,
            backup,
            routing.freshnessMs(),
            routing.minProbePauseMs(),
            routing.probeBytes(),
            routing.probeBudgetBytes(),
            routing.budgetWindowMs(),
            routing.version()
        );
    }
}
