package io.geostore.region.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;

/**
 * An incarnation is allocated on every JVM start; its marker stays in this container's stopped
 * filesystem.
 */
@Component
public class RegionalProcessRun {
    private final UUID id = UUID.randomUUID();

    public RegionalProcessRun(@Value("${REGIONAL_RUN_MARKER:/tmp/geo-process-run-id}") Path marker)
            throws IOException {
        var temporary =
                Files.createTempFile(
                    marker.toAbsolutePath().getParent(),
                    "geo-run-",
                    ".tmp"
                );
        Files.writeString(
            temporary,
            id.toString()
        );
        Files.move(
            temporary,
            marker,
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        );
    }

    public UUID id() {
        return id;
    }
}
