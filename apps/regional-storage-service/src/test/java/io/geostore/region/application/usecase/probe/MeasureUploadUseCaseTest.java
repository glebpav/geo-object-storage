package io.geostore.region.application.usecase.probe;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.geostore.region.application.boundary.*;
import io.geostore.region.domain.model.UploadRejected;

import java.io.ByteArrayInputStream;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MeasureUploadUseCaseTest {
    private final ObjectStore store=mock();
    private final ProbeCleanup cleanup=mock();
    private final AccessRules access=mock();
    private final MeasureUploadUseCase measure=new MeasureUploadUseCase(access,store,cleanup);
    private final UUID bucket=UUID.randomUUID();
    private final UUID owner=UUID.randomUUID();

    @Test
    void latencyProbeHasNoStoredObject() throws Exception {
        measure.execute(bucket,owner,-1,new ByteArrayInputStream(new byte[0]));
        verify(access).require(bucket,owner,AccessRules.Action.WRITE);
        verifyNoInteractions(store,cleanup);
    }

    @Test
    void boundedUnknownLengthProbeWritesAndCleansUp() throws Exception {
        measure.execute(bucket,owner,-1,new ByteArrayInputStream(new byte[]{1,2,3}));
        var order=inOrder(cleanup,store);
        order.verify(cleanup).reserve(startsWith("probes/"));
        order.verify(store).putVerified(startsWith("probes/"),any(),eq(3L),anyString());
        order.verify(store).remove(startsWith("probes/"));
        order.verify(cleanup).finish(startsWith("probes/"));
    }

    @Test
    void rejectsMoreThanTheMaximumEvenWithoutContentLength() {
        byte[] oversized=new byte[(1<<20)+1];
        assertThatThrownBy(()->measure.execute(bucket,owner,-1,new ByteArrayInputStream(oversized)))
                .isInstanceOfSatisfying(
                    UploadRejected.class,
                    error -> assertThat(error.reason()).isEqualTo(UploadRejected.Reason.PROBE_TOO_LARGE)
                );
        verifyNoInteractions(store,cleanup);
    }
}
