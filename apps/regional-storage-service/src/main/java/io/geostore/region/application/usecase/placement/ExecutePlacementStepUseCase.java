package io.geostore.region.application.usecase.placement;

import io.geostore.region.application.boundary.ClosedSourceReads;
import io.geostore.region.application.boundary.ObjectStore;
import io.geostore.region.application.boundary.PeerObjectSource;
import io.geostore.region.application.boundary.PlacementCoordinator;
import io.geostore.region.application.boundary.PlacementJournal;
import io.geostore.region.application.boundary.PlacementResults;
import io.geostore.region.domain.model.PlacementAttempt;
import io.geostore.region.domain.model.PlacementFenced;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

@Service
public class ExecutePlacementStepUseCase {
    private final PlacementCoordinator placementCoordinator;
    private final PlacementJournal placementJournal;
    private final PeerObjectSource peerObjectSource;
    private final ObjectStore objectStore;
    private final ClosedSourceReads closedSourceReads;
    private final PlacementResults placementResults;
    private final String regionId;

    public ExecutePlacementStepUseCase(
        PlacementCoordinator placementCoordinator,
        PlacementJournal placementJournal,
        PeerObjectSource peerObjectSource,
        ObjectStore objectStore,
        ClosedSourceReads closedSourceReads,
        PlacementResults placementResults,
        @Value("${REGION_ID}") String regionId
    ) {
        this.placementCoordinator = placementCoordinator;
        this.placementJournal = placementJournal;
        this.peerObjectSource = peerObjectSource;
        this.objectStore = objectStore;
        this.closedSourceReads = closedSourceReads;
        this.placementResults = placementResults;
        this.regionId = regionId;
    }

    public void execute(UUID stepId) throws IOException {
        PlacementAttempt attempt = placementCoordinator.claim(stepId);
        if (attempt.done()) {
            return;
        }
        if (!stepId.equals(attempt.stepId()) || !regionId.equals(attempt.targetRegion())) {
            throw new IllegalStateException("Unexpected placement destination");
        }
        if ("RETIRE".equals(attempt.kind())) {
            if (!placementJournal.closeAndCheckUnused(attempt)) {
                throw new IllegalStateException("Readers still hold the retired representation");
            }
            objectStore.remove(attempt.physicalKey());
            placementJournal.removed(attempt);
            placementCoordinator.complete(
                attempt,
                0L,
                ""
            );
            return;
        }
        if (!"COPY".equals(attempt.kind()) && !"RECOMPRESS".equals(attempt.kind())) {
            throw new IllegalArgumentException("Unsupported placement operation");
        }
        Path encoded = Files.createTempFile(
            "geo-placement-",
            ".part"
        );
        try (var heartbeat =
                Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory())) {
            var renewal =
                    heartbeat.scheduleWithFixedDelay(
                        () -> placementCoordinator.renew(attempt),
                        5,
                        5,
                        TimeUnit.SECONDS
                    );
            try {
                transfer(
                    attempt,
                    encoded
                );
            } finally {
                renewal.cancel(true);
                heartbeat.shutdownNow();
            }
        } finally {
            Files.deleteIfExists(encoded);
        }
    }

    private void transfer(
        PlacementAttempt attempt,
        Path encoded
    ) throws IOException {
        String encodedChecksum;
        try {
            encodedChecksum = copy(
                attempt,
                encoded
            );
        } finally {
            closedSourceReads.record(attempt);
            placementCoordinator.releaseSource(attempt);
            closedSourceReads.delivered(attempt);
        }
        long encodedSize = Files.size(encoded);
        placementCoordinator.renew(attempt);
        placementResults.writing(attempt);
        try {
            objectStore.putVerified(
                attempt.physicalKey(),
                encoded,
                encodedSize,
                encodedChecksum
            );
        } catch (RuntimeException error) {
            placementResults.abandon(attempt);
            throw error;
        }
        placementResults.verified(
                new PlacementResults.Candidate(
                    attempt,
                    encodedSize,
                    encodedChecksum
                ));
        placementJournal.verified(
            attempt,
            encodedSize,
            encodedChecksum
        );
        try {
            placementCoordinator.complete(
                attempt,
                encodedSize,
                encodedChecksum
            );
        } catch (PlacementFenced rejected) {
            placementResults.abandon(attempt);
            return;
        }
        placementResults.clear(attempt);
    }

    private String copy(
        PlacementAttempt attempt,
        Path destination
    ) throws IOException {
        MessageDigest sourceDigest = digest();
        MessageDigest encodedDigest = digest();
        long count = 0;
        try (var raw = peerObjectSource.open(
            attempt.sourceRegion(),
            attempt.sourcePhysicalKey()
        );
                var decoded = decode(
                    raw,
                    attempt.sourceProfile()
                );
                var input = new DigestInputStream(
                    decoded,
                    sourceDigest
                );
                var file = Files.newOutputStream(destination);
                var hashingFile = new DigestOutputStream(
                    file,
                    encodedDigest
                );
                var output = encode(
                    hashingFile,
                    attempt.targetProfile()
                )) {
            byte[] buffer = new byte[64 * 1024];
            int length;
            while ((length = input.read(buffer)) != -1) {
                count += length;
                if (count > attempt.sourceSize()) {
                    throw new IOException("Source exceeds published size");
                }
                output.write(
                    buffer,
                    0,
                    length
                );
            }
        }
        String checksum = HexFormat.of().formatHex(sourceDigest.digest());
        if (count != attempt.sourceSize() || !checksum.equalsIgnoreCase(attempt.checksum())) {
            throw new IOException("Physical source differs from published content");
        }
        return HexFormat.of().formatHex(encodedDigest.digest());
    }

    private static InputStream decode(
        InputStream input,
        String profile
    ) throws IOException {
        return switch (profile) {
            case "NONE" -> input;
            case "GZIP" -> new GZIPInputStream(input);
            default -> throw new IllegalArgumentException("Unsupported source profile");
        };
    }

    private static OutputStream encode(
        OutputStream output,
        String profile
    ) throws IOException {
        return switch (profile) {
            case "NONE" -> output;
            case "GZIP" -> new GZIPOutputStream(output);
            default -> throw new IllegalArgumentException("Unsupported target profile");
        };
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
