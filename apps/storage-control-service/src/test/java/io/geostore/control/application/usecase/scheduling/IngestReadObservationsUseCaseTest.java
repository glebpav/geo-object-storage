package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.ReadObservations;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class IngestReadObservationsUseCaseTest {
    private final ReadObservations readObservations = mock();
    private final IngestReadObservationsUseCase ingestReadObservationsUseCase =
            new IngestReadObservationsUseCase(readObservations);
    private final Instant start = Instant.parse("2025-01-01T00:00:00Z");

    @Test
    void rejectsTheWholeBatchBeforeRecordingAnyRead() {
        var batch = new ReadObservations.Batch(
                start,
                start.plusSeconds(10),
                List.of(
                        event("ORIGIN"),
                        event("UNSUPPORTED")
                )
        );
        assertThatThrownBy(() -> ingestReadObservationsUseCase.execute(
                "B",
                batch
        )).isInstanceOf(IngestReadObservationsUseCase.InvalidObservation.class);
        verifyNoInteractions(readObservations);
    }

    @Test
    void acceptsOneCompleteObservationWindow() {
        var batch = new ReadObservations.Batch(
                start,
                start.plusSeconds(10),
                List.of(event("SERVED"))
        );
        ingestReadObservationsUseCase.execute(
                "B",
                batch
        );
        verify(readObservations).ingest(
                "B",
                batch
        );
    }

    private ReadObservations.Event event(String kind) {
        return new ReadObservations.Event(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                kind,
                start.plusSeconds(5),
                "A"
        );
    }
}
