package io.geostore.region.application.boundary;

import java.nio.file.Path;

public interface ObjectStore {
    void putVerified(
            String physicalKey,
            Path source,
            long size,
            String checksumHex
    );

    void remove(String physicalKey);
}
