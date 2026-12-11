package io.geostore.region.domain.model;

import java.util.UUID;

public record MultipartSession(
        UUID id,
        Upload upload,
        Manifest manifest,
        String physicalKey,
        String storeUploadId,
        String state) {
    public record Manifest(
        UUID attemptId,
        long sourceBytes,
        int partBytes,
        String sourceChecksum
    ) {
        public Manifest {
            if (attemptId == null
                    || sourceBytes < 1
                    || partBytes < 1
                    || partBytes > 128 * 1024 * 1024
                    || (sourceBytes > partBytes && partBytes < 5 * 1024 * 1024)
                    || 1 + (sourceBytes - 1) / partBytes > 10_000
                    || sourceChecksum == null
                    || !sourceChecksum.matches("[a-fA-F0-9]{64}")) {
                throw new IllegalArgumentException("Invalid multipart manifest");
            }
            sourceChecksum = sourceChecksum.toLowerCase(java.util.Locale.ROOT);
        }

        public int count() {
            return Math.toIntExact(1 + (sourceBytes - 1) / partBytes);
        }

        public long length(int number) {
            if (number < 1 || number > count()) {
                throw new IllegalArgumentException("Invalid part number");
            }
            return Math.min(
                partBytes,
                sourceBytes - (long) (number - 1) * partBytes
            );
        }
    }

    public record Part(int number, String checksum, String receipt) {}

    public record Key(UUID bucketId, UUID ownerId, UUID sessionId) {}

    public VerifiedUpload verified() {
        return new VerifiedUpload(
            upload,
            id,
            physicalKey,
            manifest.sourceBytes(),
            manifest.sourceChecksum()
        );
    }
}
