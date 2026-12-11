package io.geostore.control.application.boundary.links;

import io.geostore.control.domain.model.links.DownloadGrant;

public interface LinkSigner {
    String signLink(DownloadGrant grant);

    DownloadGrant verifyLink(String token);

    String signRoute(
        DownloadGrant grant,
        String region,
        String originRegion
    );
}
