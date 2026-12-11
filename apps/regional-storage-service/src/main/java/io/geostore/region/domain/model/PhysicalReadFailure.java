package io.geostore.region.domain.model;

public class PhysicalReadFailure extends RuntimeException {
    private final boolean missing;

    public PhysicalReadFailure(
        boolean missing,
        Throwable cause
    ) {
        super(
            missing ? "Physical representation unavailable" : "Object store unavailable",
            cause
        );
        this.missing = missing;
    }

    public boolean isMissing() {
        return missing;
    }
}
