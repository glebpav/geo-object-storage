package io.geostore.region.application.usecase.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.boundary.ObjectStore;
import io.geostore.region.application.boundary.ReplicaPublisher;
import io.geostore.region.application.boundary.UploadJournal;
import io.geostore.region.domain.model.Upload;
import io.geostore.region.domain.model.VerifiedUpload;
import io.geostore.region.domain.model.WriteResult;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;

class PutObjectUseCaseTest {
    private final AccessRules accessRules = mock();
    private final ObjectStore objectStore = mock();
    private final ReplicaPublisher replicaPublisher = mock();
    private final UploadJournal uploadJournal = mock();
    private final PublishVerifiedUploadUseCase publish = new PublishVerifiedUploadUseCase(
            replicaPublisher, uploadJournal, objectStore);
    private final PutObjectUseCase put = new PutObjectUseCase(accessRules, uploadJournal, objectStore, publish);
    private final Upload upload = new Upload(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "report", null, "text/plain");
    private final byte[] bytes = {'a', 'b', 'c'};
    private final String sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test
    void retriesLostRegistrationWithoutReuploadingOrDeletingBytes() throws Exception {
        var payload = ArgumentCaptor.forClass(VerifiedUpload.class);
        doAnswer(invocation -> {
            Path temporary = invocation.getArgument(1);
            assertThat(Files.readAllBytes(temporary)).isEqualTo(bytes);
            return null;
        }).when(objectStore).putVerified(any(), any(), eq(3L), eq(sha));
        when(replicaPublisher.publish(any())).thenThrow(new IllegalStateException("lost response"));
        assertThatThrownBy(() -> put.execute(upload, new ByteArrayInputStream(bytes), 3))
                .hasMessage("lost response");
        verify(uploadJournal).verify(payload.capture());
        var verified = payload.getValue();
        var receipt = new WriteResult(upload.operationId(), UUID.randomUUID(), "SUCCEEDED", null, null,
                verified.representationId());
        doReturn(receipt).when(replicaPublisher).publish(verified);
        assertThat(publish.execute(verified)).isEqualTo(receipt);
        verify(uploadJournal).finish(verified.representationId(), true);
        verify(objectStore, never()).remove(any());
    }

    @Test
    void authorizesBeforeReadingBytesOrCreatingPhysicalAttempt() {
        doThrow(new AccessDeniedException("denied")).when(accessRules).require(any(), any(), any());
        assertThatThrownBy(() -> put.execute(upload, new ByteArrayInputStream(bytes), 3))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(objectStore, uploadJournal, replicaPublisher);
    }

    @Test
    void incompleteBodyNeverBecomesReady() {
        assertThatThrownBy(() -> put.execute(upload, new ByteArrayInputStream(bytes), 9))
                .isInstanceOf(IOException.class);
        verify(objectStore, never()).putVerified(any(), any(), anyLong(), any());
        verifyNoInteractions(replicaPublisher);
    }

    @Test
    void removesOnlyLosingPhysicalAttemptAfterConfirmedReplay() {
        var local = new VerifiedUpload(upload, UUID.randomUUID(), "losing-key", 3, sha);
        var receipt = new WriteResult(upload.operationId(), UUID.randomUUID(), "SUCCEEDED", null, null,
                UUID.randomUUID());
        when(replicaPublisher.publish(local)).thenReturn(receipt);
        assertThat(publish.execute(local)).isEqualTo(receipt);
        verify(objectStore).remove("losing-key");
        verify(uploadJournal).finish(local.representationId(), false);
    }
}
