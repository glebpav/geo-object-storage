package io.geostore.control.adapter.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.bind.annotation.*;

@RestController
class BootstrapController {
    record Region(String id, String endpoint) {}
    record Bootstrap(
            List<Region> regions, String recommendedRegion, String fallbackRegion,
            long freshnessMs, long minProbePauseMs, int probeBytes
    ) {}

    private final JdbcClient jdbcClient;
    private final String fallback;
    private final List<NetworkRegion> networkRegions;
    private record NetworkRegion(IpAddressMatcher range, String region) {}

    BootstrapController(
            JdbcClient jdbcClient,
            @Value("${SDK_FALLBACK_REGION:A}") String fallback,
            @Value("${SDK_REGION_NETWORKS:}") String networks
    ) {
        this.jdbcClient = jdbcClient;
        this.fallback = fallback;
        this.networkRegions = Arrays.stream(networks.split(",")).filter(value -> !value.isBlank()).map(value -> {
            var pair = value.split("=", 2);
            return new NetworkRegion(new IpAddressMatcher(pair[0]), pair[1]);
        }).toList();
    }

    @GetMapping("/v1/bootstrap")
    Bootstrap bootstrap(
            HttpServletRequest request,
            @RequestParam(required = false) String regionHint
    ) {
        var regions = jdbcClient.sql("SELECT id,endpoint FROM region WHERE state='SERVING' ORDER BY id")
                .query(Region.class).list();
        if (regions.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "No serving region");
        }
        List<String> ids = regions.stream().map(Region::id).toList();
        String backup = ids.contains(fallback) ? fallback : ids.getFirst();
        String selected = networkRegions.stream().filter(entry -> entry.range().matches(request.getRemoteAddr()))
                .map(NetworkRegion::region).filter(ids::contains).findFirst()
                .orElse(regionHint != null && ids.contains(regionHint) ? regionHint : backup);
        return new Bootstrap(regions, selected, backup, 300_000, 60_000, 65_536);
    }
}
