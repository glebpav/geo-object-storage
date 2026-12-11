package io.geostore.control.application.boundary;

import java.util.UUID;

public interface BarrierAcknowledgements {
    void acknowledge(
        UUID operation,
        String region,
        long revision
    );
}
