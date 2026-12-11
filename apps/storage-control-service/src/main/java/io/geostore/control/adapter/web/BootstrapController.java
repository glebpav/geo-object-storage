package io.geostore.control.adapter.web;

import io.geostore.control.application.usecase.bootstrap.GetStorageDirectoryUseCase;
import io.geostore.control.application.usecase.bootstrap.GetStorageDirectoryUseCase.Bootstrap;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;

@RestController
class BootstrapController {
    private final GetStorageDirectoryUseCase getStorageDirectoryUseCase;
    private final List<NetworkRegion> networkRegions;

    private record NetworkRegion(IpAddressMatcher range, String region) {}

    BootstrapController(
        GetStorageDirectoryUseCase getStorageDirectoryUseCase,
        @Value("${SDK_REGION_NETWORKS:}") String networks
    ) {
        this.getStorageDirectoryUseCase = getStorageDirectoryUseCase;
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
        var matches =
                networkRegions.stream()
                        .filter(entry -> entry.range().matches(request.getRemoteAddr()))
                        .map(NetworkRegion::region)
                        .toList();
        try {
            return getStorageDirectoryUseCase.execute(
                matches,
                regionHint
            );
        } catch (GetStorageDirectoryUseCase.NoServingRegions empty) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "No serving region",
                empty
            );
        }
    }
}
