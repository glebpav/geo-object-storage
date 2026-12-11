package io.geostore.control.adapter.web.links;

import io.geostore.control.application.usecase.links.*;
import io.geostore.control.domain.model.links.DownloadLinkRejected;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.net.URI;
import java.util.*;

@RestController
public class StorageLinksController {
    public record Lifetime(long ttlSeconds) {}

    private record Network(IpAddressMatcher range, String region) {}

    private final IssueLinkUseCase issueLinkUseCase;
    private final ResolveBrowserRouteUseCase resolveBrowserRouteUseCase;
    private final StorageLinkTokens storageLinkTokens;
    private final List<Network> networks;
    private final String fallback;

    public StorageLinksController(
        IssueLinkUseCase issueLinkUseCase,
        ResolveBrowserRouteUseCase resolveBrowserRouteUseCase,
        StorageLinkTokens storageLinkTokens,
        @Value("${SDK_REGION_NETWORKS:}") String regionsByNetwork,
        @Value("${SDK_FALLBACK_REGION:A}") String fallback
    ) {
        this.issueLinkUseCase = issueLinkUseCase;
        this.resolveBrowserRouteUseCase = resolveBrowserRouteUseCase;
        this.storageLinkTokens = storageLinkTokens;
        this.fallback = fallback;
        this.networks =
                Arrays.stream(regionsByNetwork.split(","))
                        .filter(value -> !value.isBlank())
                        .map(
                                value -> {
                                    String[] pair = value.split(
                                        "=",
                                        2
                                    );
                                    return new Network(
                                        new IpAddressMatcher(pair[0]),
                                        pair[1]
                                    );
                                })
                        .toList();
    }

    @PostMapping("/v1/buckets/{bucketId}/links")
    public ResponseEntity<IssueLinkUseCase.Issued> issue(
        @PathVariable UUID bucketId,
        @RequestParam String key,
        @RequestBody Lifetime lifetime,
        @AuthenticationPrincipal Jwt jwt
    ) {
        var link =
                issueLinkUseCase.execute(
                    bucketId,
                    key,
                    UUID.fromString(jwt.getSubject()),
                    lifetime.ttlSeconds()
                );
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(link);
    }

    @GetMapping("/s/{link}")
    public ResponseEntity<Void> open(
        @PathVariable String link,
        HttpServletRequest request
    ) {
        return redirect(
                new ResolveBrowserRouteUseCase.Request(
                    link,
                    null,
                    null,
                    preferred(request)
                ));
    }

    @GetMapping("/public/v1/objects")
    public ResponseEntity<Void> publicObject(
        @RequestParam UUID bucketId,
        @RequestParam String key,
        HttpServletRequest request
    ) {
        return redirect(
                new ResolveBrowserRouteUseCase.Request(
                    null,
                    bucketId,
                    key,
                    preferred(request)
                ));
    }

    @GetMapping("/public/v1/link-keys")
    public Map<String, Object> signingKeys() {
        return storageLinkTokens.publicKeys();
    }

    private String preferred(HttpServletRequest request) {
        return networks.stream()
                .filter(network -> network.range().matches(request.getRemoteAddr()))
                .map(Network::region)
                .findFirst()
                .orElse(fallback);
    }

    private ResponseEntity<Void> redirect(ResolveBrowserRouteUseCase.Request request) {
        URI location = resolveBrowserRouteUseCase.execute(request);
        return ResponseEntity.status(HttpStatus.TEMPORARY_REDIRECT)
                .location(location)
                .cacheControl(CacheControl.noStore())
                .header(
                    "Referrer-Policy",
                    "no-referrer"
                )
                .build();
    }

    @ExceptionHandler(DownloadLinkRejected.class)
    void rejected(
        DownloadLinkRejected error,
        HttpServletResponse response
    ) throws IOException {
        response.setHeader(
            "Cache-Control",
            "no-store"
        );
        HttpStatus status = switch (error.reason()) {
            case INVALID_LIFETIME -> HttpStatus.BAD_REQUEST;
            case OBJECT_MISSING -> HttpStatus.NOT_FOUND;
            case REVISION_REPLACED -> HttpStatus.GONE;
            case NO_SERVING_REGION -> HttpStatus.SERVICE_UNAVAILABLE;
            case ACCESS_WITHDRAWN -> HttpStatus.FORBIDDEN;
        };
        if (status == HttpStatus.FORBIDDEN) {
            response.setStatus(status.value());
            return;
        }
        response.sendError(
            status.value(),
            error.getMessage()
        );
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<Void> denied() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
