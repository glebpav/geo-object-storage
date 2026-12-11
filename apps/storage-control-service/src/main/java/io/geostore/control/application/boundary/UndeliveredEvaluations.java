package io.geostore.control.application.boundary;

import java.time.Duration;

public interface UndeliveredEvaluations {
    void requeue(Duration quietPeriod);
}
