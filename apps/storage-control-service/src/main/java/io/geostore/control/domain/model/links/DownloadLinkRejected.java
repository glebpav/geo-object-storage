package io.geostore.control.domain.model.links;

public final class DownloadLinkRejected extends RuntimeException {
    public enum Reason {
        INVALID_LIFETIME,
        ACCESS_WITHDRAWN,
        OBJECT_MISSING,
        REVISION_REPLACED,
        NO_SERVING_REGION
    }

    private final Reason reason;

    public DownloadLinkRejected(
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
