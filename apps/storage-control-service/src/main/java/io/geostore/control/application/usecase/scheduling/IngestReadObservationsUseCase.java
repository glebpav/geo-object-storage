package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.ReadObservations;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public final class IngestReadObservationsUseCase {
    public static final class InvalidObservation extends RuntimeException {}

    private final ReadObservations readObservations;

    public IngestReadObservationsUseCase(ReadObservations readObservations) {
        this.readObservations = readObservations;
    }

    public void execute(
            String region,
            ReadObservations.Batch batch
    ) {
        if (batch == null || batch.events() == null || batch.events().size() > 256
                || batch.since() == null || batch.until() == null
                || batch.until().isBefore(batch.since()) || batch.until().isAfter(Instant.now().plusSeconds(30))) {
            throw new InvalidObservation();
        }
        for (var event : batch.events()) {
            if (event == null || event.readId() == null || event.subjectId() == null
                    || event.revisionId() == null || event.observedAt() == null
                    || event.observedAt().isBefore(batch.since()) || event.observedAt().isAfter(batch.until())
                    || !("SERVED".equals(event.kind()) || "ORIGIN".equals(event.kind()))) {
                throw new InvalidObservation();
            }
        }
        readObservations.ingest(
                region,
                batch
        );
    }
}
