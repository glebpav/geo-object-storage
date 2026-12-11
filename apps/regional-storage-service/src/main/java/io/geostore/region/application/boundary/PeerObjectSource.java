package io.geostore.region.application.boundary;

import java.io.InputStream;

public interface PeerObjectSource {
    InputStream open(
            String region,
            String physicalKey
    );
}
