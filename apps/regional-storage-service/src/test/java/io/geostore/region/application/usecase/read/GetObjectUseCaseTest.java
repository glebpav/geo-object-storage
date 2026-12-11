package io.geostore.region.application.usecase.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.boundary.ReadAuthority;
import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.domain.model.CatalogRecord;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GetObjectUseCaseTest {
    private final AccessRules accessRules = mock();
    private final ReadAuthority readAuthority = mock();
    private final ReadCatalog readCatalog = mock();
    private final UUID bucket = UUID.randomUUID();
    private final UUID subject = UUID.randomUUID();
    private final String key = "reports/май";
    private final CatalogRecord record = new CatalogRecord(
            bucket, key, UUID.randomUUID(), 7, false, 0L, "text/plain", "", List.of(), null);
    private final GetObjectUseCase getObjectUseCase = new GetObjectUseCase(accessRules, readAuthority, readCatalog);

    @Test
    void localMissRepairsCatalogAndRechecksAdmission() {
        when(readAuthority.resolve(bucket, key)).thenReturn(record);
        var admission = new ReadCatalog.Admission(record, null, null);
        when(readCatalog.admit(bucket, key, subject, null, null, null)).thenReturn(admission);
        assertThat(getObjectUseCase.execute(bucket, key, subject, false, null, null, null))
                .isSameAs(admission);
        var order = inOrder(accessRules, readAuthority, readCatalog);
        order.verify(accessRules).require(bucket, subject, AccessRules.Action.READ);
        order.verify(readAuthority).resolve(bucket, key);
        order.verify(readCatalog).refresh(record);
        order.verify(readCatalog).admit(bucket, key, subject, null, null, null);
    }

    @Test
    void confirmedLocalRouteSkipsRoundTripUntilSdkRequestsRefresh() {
        when(readCatalog.hasEntry(bucket, key)).thenReturn(true);
        getObjectUseCase.execute(bucket, key, subject, false, null, null, null);
        verifyNoInteractions(readAuthority);
        when(readAuthority.resolve(bucket, key)).thenReturn(record);
        getObjectUseCase.execute(bucket, key, subject, true, null, null, null);
        verify(readCatalog).refresh(record);
    }
}
