package io.geostore.control.adapter.web;

import io.geostore.control.adapter.persistence.CatalogRoutes;
import io.geostore.control.application.boundary.ObjectMetadata;
import io.geostore.control.application.usecase.object.ListObjectsUseCase;
import io.geostore.control.application.usecase.object.StatObjectUseCase;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
class MetadataController {
    private final CatalogRoutes catalogRoutes;
    private final RegionIdentity regionIdentity;
    private final StatObjectUseCase statObjectUseCase;
    private final ListObjectsUseCase listObjectsUseCase;

    MetadataController(
            CatalogRoutes catalogRoutes,
            RegionIdentity regionIdentity,
            StatObjectUseCase statObjectUseCase,
            ListObjectsUseCase listObjectsUseCase
    ) {
        this.catalogRoutes = catalogRoutes;
        this.regionIdentity = regionIdentity;
        this.statObjectUseCase = statObjectUseCase;
        this.listObjectsUseCase = listObjectsUseCase;
    }

    @GetMapping("/internal/v1/route")
    CatalogRoutes.Route route(@AuthenticationPrincipal Jwt jwt, @RequestParam UUID bucketId, @RequestParam String key) {
        regionIdentity.region(jwt);
        var route = catalogRoutes.read(bucketId, key, null);
        if (route.catalogRevision() == 0) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        }
        return route;
    }

    @GetMapping("/v1/buckets/{bucketId}/metadata")
    ObjectMetadata.Metadata stat(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID bucketId, @RequestParam String key) {
        return statObjectUseCase.execute(bucketId, UUID.fromString(jwt.getSubject()), key);
    }

    @GetMapping("/v1/buckets/{bucketId}/objects")
    ObjectMetadata.Page list(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID bucketId,
            @RequestParam(defaultValue = "") String prefix,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "100") int limit
    ) {
        return listObjectsUseCase.execute(bucketId, UUID.fromString(jwt.getSubject()), prefix, cursor, limit);
    }
}
