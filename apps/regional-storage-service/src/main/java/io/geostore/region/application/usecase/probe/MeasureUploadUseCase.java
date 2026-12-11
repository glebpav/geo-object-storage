package io.geostore.region.application.usecase.probe;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.boundary.ObjectStore;
import io.geostore.region.application.boundary.ProbeCleanup;
import io.geostore.region.domain.model.UploadRejected.Reason;
import io.geostore.region.domain.model.UploadRejected;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class MeasureUploadUseCase {
    private final AccessRules accessRules;
    private final ObjectStore objectStore;
    private final ProbeCleanup probeCleanup;
    private static final int MAX_BYTES = 1 << 20;

    public MeasureUploadUseCase(
        AccessRules accessRules,
        ObjectStore objectStore,
        ProbeCleanup probeCleanup
    ) {
        this.accessRules = accessRules;
        this.objectStore = objectStore;
        this.probeCleanup = probeCleanup;
    }

    public void execute(
        UUID bucketId,
        UUID ownerId,
        long length,
        InputStream body
    )
            throws IOException, NoSuchAlgorithmException {
        accessRules.require(
            bucketId,
            ownerId,
            AccessRules.Action.WRITE
        );
        if (length > MAX_BYTES) {
            throw new UploadRejected(
                Reason.PROBE_TOO_LARGE,
                "Probe exceeds the maximum size"
            );
        }
        int limit = length < 0 ? MAX_BYTES : (int) length;
        byte[] data = body.readNBytes(limit + 1);
        if (data.length > MAX_BYTES) {
            throw new UploadRejected(
                Reason.PROBE_TOO_LARGE,
                "Probe exceeds the maximum size"
            );
        }
        if (length >= 0 && data.length != length) {
            throw new UploadRejected(
                Reason.PROBE_LENGTH_MISMATCH,
                "Probe length mismatch"
            );
        }
        if (data.length == 0) {
            return;
        }
        String key = "probes/" + UUID.randomUUID();
        String checksum =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        var file = Files.createTempFile(
            "geo-probe-",
            ".part"
        );
        try {
            Files.write(
                file,
                data
            );
            probeCleanup.reserve(key);
            try {
                objectStore.putVerified(
                    key,
                    file,
                    data.length,
                    checksum
                );
            } finally {
                objectStore.remove(key);
                probeCleanup.finish(key);
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
