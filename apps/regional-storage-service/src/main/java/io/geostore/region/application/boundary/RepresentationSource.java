package io.geostore.region.application.boundary;

import java.io.InputStream;

public interface RepresentationSource {
    InputStream open(
            String physicalKey,
            String range
    );
}
