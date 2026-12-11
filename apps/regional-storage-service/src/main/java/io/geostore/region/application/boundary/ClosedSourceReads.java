package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.PlacementAttempt;
import java.util.List;

public interface ClosedSourceReads {
    void record(PlacementAttempt attempt);
    void delivered(PlacementAttempt attempt);
    List<PlacementAttempt> pending();
}
