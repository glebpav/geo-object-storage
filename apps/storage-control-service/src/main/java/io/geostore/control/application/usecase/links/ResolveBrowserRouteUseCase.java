package io.geostore.control.application.usecase.links;

import io.geostore.control.application.boundary.links.*;
import io.geostore.control.domain.model.links.DownloadGrant;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

@Service
public class ResolveBrowserRouteUseCase {
    public record Request(
            String signedLink, UUID publicBucket, String publicKey, String preferredRegion) {}

    private final LinkCatalog linkCatalog;
    private final LinkSigner linkSigner;

    public ResolveBrowserRouteUseCase(
        LinkCatalog linkCatalog,
        LinkSigner linkSigner
    ) {
        this.linkCatalog = linkCatalog;
        this.linkSigner = linkSigner;
    }

    public URI execute(Request request) {
        var supplied =
                request.signedLink() == null ? null : linkSigner.verifyLink(request.signedLink());
        boolean publicRead = supplied == null;
        UUID bucket = publicRead ? request.publicBucket() : supplied.bucketId();
        String key = publicRead ? request.publicKey() : supplied.key();
        var current =
                linkCatalog.current(
                    bucket,
                    key,
                    publicRead ? null : supplied.ownerId(),
                    publicRead
                );
        var grant =
                publicRead
                        ? new DownloadGrant(
                            bucket,
                            key,
                            current.revisionId(),
                            null,
                            0,
                            true,
                            Instant.now().plusSeconds(60)
                        )
                        : supplied;
        if (current.generation() != grant.generation()
                || !Instant.now().isBefore(grant.expiresAt())) {
            throw new AccessDeniedException("Link grant is no longer active");
        }
        if (!current.revisionId().equals(grant.revisionId())) {
            throw new ResponseStatusException(
                HttpStatus.GONE,
                "Linked revision was replaced"
            );
        }
        var candidate =
                current.candidates().stream()
                        .filter(region -> region.regionId().equals(request.preferredRegion()))
                        .findFirst()
                        .or(() -> current.candidates().stream().findFirst())
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                            HttpStatus.SERVICE_UNAVAILABLE,
                                            "No ready copy"
                                        ));
        if (!"https".equalsIgnoreCase(candidate.endpoint().getScheme())
                || candidate.endpoint().getHost() == null) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Invalid serving endpoint"
            );
        }
        return candidate
                .endpoint()
                .resolve(
                        "/public/v1/download?ticket="
                                + linkSigner.signRoute(
                                    grant,
                                    candidate.regionId(),
                                    request.preferredRegion() == null ? candidate.regionId() : request.preferredRegion()
                                ));
    }
}
