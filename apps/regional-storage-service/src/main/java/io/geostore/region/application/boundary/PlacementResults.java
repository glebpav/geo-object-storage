package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.PlacementAttempt;

import java.util.List;

public interface PlacementResults {
    record Candidate(PlacementAttempt attempt, long size, String checksum) {}

    void writing(PlacementAttempt attempt);

    void verified(Candidate candidate);

    void clear(PlacementAttempt attempt);

    void abandon(PlacementAttempt attempt);

    List<Candidate> pending();

    List<String> abandoned();

    void swept(String physicalKey);
}
