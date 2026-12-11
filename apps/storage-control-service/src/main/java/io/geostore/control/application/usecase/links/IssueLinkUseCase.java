package io.geostore.control.application.usecase.links;

import io.geostore.control.application.boundary.links.*;
import io.geostore.control.domain.model.links.DownloadGrant;
import io.geostore.control.domain.model.links.DownloadLinkRejected.Reason;
import io.geostore.control.domain.model.links.DownloadLinkRejected;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class IssueLinkUseCase {
    public record Issued(
            URI url,
            Instant expiresAt,
            UUID revisionId
    ) {}

    private final LinkCatalog linkCatalog;
    private final LinkSigner linkSigner;
    private final URI downloadBase;
    private final long maxTtl;

    public IssueLinkUseCase(
        LinkCatalog linkCatalog,
        LinkSigner linkSigner,
        @Value("${DOWNLOAD_ORIGIN:https://localhost:18443}") URI downloadBase,
        @Value("${storage.link-max-ttl-seconds:86400}") long maxTtl
    ) {
        if (!"https".equalsIgnoreCase(downloadBase.getScheme()) || downloadBase.getHost() == null) {
            throw new IllegalArgumentException("Download origin must be HTTPS");
        }
        this.linkCatalog = linkCatalog;
        this.linkSigner = linkSigner;
        this.downloadBase = downloadBase;
        this.maxTtl = maxTtl;
    }

    public Issued execute(
        UUID bucketId,
        String key,
        UUID ownerId,
        long ttlSeconds
    ) {
        if (ttlSeconds < 1 || ttlSeconds > maxTtl) {
            throw new DownloadLinkRejected(
                Reason.INVALID_LIFETIME,
                "Link lifetime outside configured bounds"
            );
        }
        var current = linkCatalog.current(
            bucketId,
            key,
            ownerId,
            false
        );
        Instant end = Instant.now().plusSeconds(ttlSeconds).truncatedTo(ChronoUnit.SECONDS);
        var grant =
                new DownloadGrant(
                    bucketId,
                    key,
                    current.revisionId(),
                    ownerId,
                    current.generation(),
                    false,
                    end
                );
        return new Issued(
            downloadBase.resolve("/s/" + linkSigner.signLink(grant)),
            end,
            current.revisionId()
        );
    }
}
