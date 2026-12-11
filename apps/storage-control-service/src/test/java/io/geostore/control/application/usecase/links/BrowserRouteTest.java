package io.geostore.control.application.usecase.links;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.geostore.control.application.boundary.links.*;
import io.geostore.control.domain.model.links.DownloadGrant;
import io.geostore.control.domain.model.links.DownloadLinkRejected;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BrowserRouteTest {
    private final LinkCatalog catalog = mock();
    private final LinkSigner signer = mock();
    private final ResolveBrowserRouteUseCase resolve = new ResolveBrowserRouteUseCase(catalog, signer);
    private final UUID bucket = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID revision = UUID.randomUUID();
    private final DownloadGrant grant = new DownloadGrant(
            bucket,"reports/file",revision,owner,2,false,Instant.now().plusSeconds(60));

    @Test
    void reopensOriginalLinkOnAnotherReadyRegionAfterMove() {
        var b = new LinkCatalog.Candidate("B", URI.create("https://b"));
        var c = new LinkCatalog.Candidate("C", URI.create("https://c"));
        var request = new ResolveBrowserRouteUseCase.Request("original",null,null,"B");
        when(signer.verifyLink("original")).thenReturn(grant);
        when(catalog.current(bucket,grant.key(),owner,false)).thenReturn(
                new LinkCatalog.Current(revision,2,List.of(b,c)),new LinkCatalog.Current(revision,2,List.of(c)));
        when(signer.signRoute(grant,"B","B")).thenReturn("route-b");
        when(signer.signRoute(grant,"C","B")).thenReturn("route-c");
        assertThat(resolve.execute(request)).isEqualTo(URI.create("https://b/public/v1/download?ticket=route-b"));
        assertThat(resolve.execute(request)).isEqualTo(URI.create("https://c/public/v1/download?ticket=route-c"));
    }

    @Test
    void regrantNeverRevivesEarlierGeneration() {
        when(signer.verifyLink("old")).thenReturn(grant);
        when(catalog.current(bucket,grant.key(),owner,false)).thenReturn(new LinkCatalog.Current(revision,3,List.of()));
        assertThatThrownBy(() -> resolve.execute(new ResolveBrowserRouteUseCase.Request("old",null,null,"B")))
                .isInstanceOfSatisfying(
                    DownloadLinkRejected.class,
                    error -> assertThat(error.reason()).isEqualTo(DownloadLinkRejected.Reason.ACCESS_WITHDRAWN)
                );
        verify(signer,never()).signRoute(any(),any(),any());
    }

    @Test
    void replacingTheObjectCannotRedirectAnOldLinkToNewData() {
        when(signer.verifyLink("old")).thenReturn(grant);
        when(catalog.current(bucket,grant.key(),owner,false)).thenReturn(
                new LinkCatalog.Current(UUID.randomUUID(),2,List.of()));
        assertThatThrownBy(() -> resolve.execute(new ResolveBrowserRouteUseCase.Request("old",null,null,"A")))
                .isInstanceOfSatisfying(
                    DownloadLinkRejected.class,
                    error -> assertThat(error.reason()).isEqualTo(DownloadLinkRejected.Reason.REVISION_REPLACED)
                );
    }
}
