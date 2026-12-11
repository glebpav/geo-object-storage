package io.geostore.region.application.usecase.placement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.geostore.region.adapter.control.PlacementResultRecovery;
import io.geostore.region.application.boundary.*;
import io.geostore.region.domain.model.PlacementAttempt;
import io.geostore.region.domain.model.PlacementFenced;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class ExecutePlacementStepUseCaseTest {
    private final ObjectStore objectStore = mock();
    private final PlacementCoordinator coordinator = mock();
    private final PlacementJournal journal = mock();
    private final PeerObjectSource source = mock();
    private final ClosedSourceReads closedReads = mock();
    private final PlacementResults results = mock();
    private final ExecutePlacementStepUseCase worker = new ExecutePlacementStepUseCase(
            coordinator, journal, source, objectStore, closedReads, results, "C");
    private final PlacementResultRecovery recovery = new PlacementResultRecovery(
            results, journal, coordinator, objectStore);

    private static final String CHECKSUM = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private PlacementAttempt attempt(String kind) {
        var attempt = new PlacementAttempt(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                3, kind, "C", "B", "source", "NONE", 3, CHECKSUM, "GZIP", UUID.randomUUID(), "target", false);
        when(coordinator.claim(attempt.stepId())).thenReturn(attempt);
        return attempt;
    }

    @Test
    void writesOnlyVerifiedRepresentationBeforeReportingSuccess() throws Exception {
        var attempt = attempt("COPY");
        when(source.open("B", "source")).thenReturn(new ByteArrayInputStream(new byte[]{'a','b','c'}));
        doAnswer(invocation -> {
            Path encoded = invocation.getArgument(1);
            try (var decompressed = new GZIPInputStream(Files.newInputStream(encoded))) {
                assertThat(decompressed.readAllBytes()).containsExactly('a','b','c');
            }
            return null;
        }).when(objectStore).putVerified(eq("target"), any(), anyLong(), anyString());

        worker.execute(attempt.stepId());

        var order = inOrder(closedReads, coordinator, objectStore, journal);
        order.verify(closedReads).record(attempt);
        order.verify(coordinator).releaseSource(attempt);
        order.verify(objectStore).putVerified(eq("target"), any(), anyLong(), anyString());
        order.verify(journal).verified(eq(attempt), anyLong(), anyString());
        order.verify(coordinator).complete(eq(attempt), anyLong(), anyString());
    }

    @Test
    void interruptedSourceCannotBePublished() {
        var attempt = attempt("RECOMPRESS");
        when(source.open("B", "source")).thenReturn(new ByteArrayInputStream(new byte[2]));
        assertThatThrownBy(() -> worker.execute(attempt.stepId())).isInstanceOf(IOException.class);
        verify(coordinator).releaseSource(attempt);
        verifyNoInteractions(journal, objectStore);
    }

    @ParameterizedTest
    @ValueSource(strings = {"COPY", "RECOMPRESS"})
    void fencedResultIsQueuedForCleanupBeforeTheWorkerReturns(String kind) throws Exception {
        var attempt = attempt(kind);
        when(source.open("B", "source")).thenReturn(new ByteArrayInputStream(new byte[]{'a','b','c'}));
        doThrow(new PlacementFenced()).when(coordinator).complete(eq(attempt), anyLong(), anyString());

        worker.execute(attempt.stepId());

        var order = inOrder(journal, coordinator, results);
        order.verify(journal).verified(eq(attempt), anyLong(), anyString());
        order.verify(coordinator).complete(eq(attempt), anyLong(), anyString());
        order.verify(results).abandon(attempt);
        verify(results, never()).clear(attempt);
        when(results.abandoned()).thenReturn(List.of(attempt.physicalKey()));
        recovery.resume();
        verify(objectStore).remove(attempt.physicalKey());
        verify(objectStore, never()).remove(attempt.sourcePhysicalKey());
        verify(results).swept(attempt.physicalKey());
    }

    @Test
    void lostResultResponseKeepsTheVerifiedCandidateForIdempotentReplay() throws Exception {
        var attempt = attempt("COPY");
        when(source.open("B", "source")).thenReturn(new ByteArrayInputStream(new byte[]{'a','b','c'}));
        doThrow(new IllegalStateException("Connection closed")).doNothing()
                .when(coordinator).complete(eq(attempt), anyLong(), anyString());

        assertThatThrownBy(() -> worker.execute(attempt.stepId())).isInstanceOf(IllegalStateException.class);

        var candidate = ArgumentCaptor.forClass(PlacementResults.Candidate.class);
        verify(results).verified(candidate.capture());
        verify(results, never()).clear(attempt);
        when(results.pending()).thenReturn(List.of(candidate.getValue()));
        recovery.resume();
        verify(coordinator, times(2)).complete(
                attempt, candidate.getValue().size(), candidate.getValue().checksum());
        verify(results).clear(attempt);
        verify(results, never()).abandon(attempt);
        verify(objectStore, never()).remove(anyString());
    }

    @Test
    void openedReadHoldsPhysicalRetirement() {
        var attempt = attempt("RETIRE");
        when(journal.closeAndCheckUnused(attempt)).thenReturn(false, true);
        assertThatThrownBy(() -> worker.execute(attempt.stepId())).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(objectStore);
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> worker.execute(attempt.stepId()));
        verify(objectStore).remove("target");
        verify(objectStore, never()).remove("source");
        verifyNoInteractions(results);
        verify(coordinator).complete(attempt, 0, "");
    }
}
