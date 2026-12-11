package io.geostore.region.domain.model;

public final class UploadRejected extends RuntimeException {
    public enum Reason {
        INVALID_PART,
        SESSION_CONFLICT,
        UNKNOWN_SESSION,
        ASSEMBLED_CHECKSUM_MISMATCH,
        PROBE_TOO_LARGE,
        PROBE_LENGTH_MISMATCH
    }

    private final Reason reason;

    public UploadRejected(
        Reason reason,
        String message
    ) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
