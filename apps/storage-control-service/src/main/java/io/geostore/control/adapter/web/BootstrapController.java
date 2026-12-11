package io.geostore.control.adapter.web;

import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;

@RestController
class BootstrapController {
    record Region(String id, String endpoint) {}

    record Bootstrap(
            List<Region> regions,
            String recommendedRegion,
            String fallbackRegion,
            long freshnessMs,
            long minProbePauseMs,
            int probeBytes,
            long probeBudgetBytes,
            long budgetWindowMs,
            long routingVersion) {}

    private final JdbcClient jdbcClient;
    private final ConsoleConfiguration consoleConfiguration;
    private final List<NetworkRegion> networkRegions;

    private record NetworkRegion(IpAddressMatcher range, String region) {}

    BootstrapController(
        JdbcClient jdbcClient,
        ConsoleConfiguration consoleConfiguration,
        @Value("${SDK_REGION_NETWORKS:}") String networks
    ) {
        this.jdbcClient = jdbcClient;
        this.consoleConfiguration = consoleConfiguration;
        this.networkRegions =
                Arrays.stream(networks.split(","))
                        .filter(value -> !value.isBlank())
                        .map(
                                value -> {
                                    var pair = value.split(
                                        "=",
                                        2
                                    );
                                    return new NetworkRegion(
                                        new IpAddressMatcher(pair[0]),
                                        pair[1]
                                    );
                                })
                        .toList();
    }

    @GetMapping("/v1/bootstrap")
    Bootstrap bootstrap(
        HttpServletRequest request,
        @RequestParam(required = false) String regionHint
    ) {
        var regions =
                jdbcClient
                        .sql("SELECT id,endpoint FROM region WHERE state='SERVING' ORDER BY id")
                        .query(Region.class)
                        .list();
        if (regions.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "No serving region"
            );
        }
        List<String> ids = regions.stream().map(Region::id).toList();
        var routing = consoleConfiguration.currentRouting();
        String backup =
                ids.contains(routing.fallbackRegion()) ? routing.fallbackRegion() : ids.getFirst();
        String selected =
                networkRegions.stream()
                        .filter(entry -> entry.range().matches(request.getRemoteAddr()))
                        .map(NetworkRegion::region)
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
