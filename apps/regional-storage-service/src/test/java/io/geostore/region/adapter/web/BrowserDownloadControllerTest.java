package io.geostore.region.adapter.web;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.application.boundary.RepresentationSource;
import io.geostore.region.application.usecase.read.OpenBrowserLinkUseCase;
import io.geostore.region.domain.model.CatalogRecord;
import java.io.*;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class BrowserDownloadControllerTest {
    @Test
    void returnsOriginalBinaryOrNegotiatedGzipForSameCopy() throws Exception {
        byte[] bytes = {0,1,2,3,4};
        var encoded = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(encoded)) {
            gzip.write(bytes);
        }
        var replica = new CatalogRecord.Replica("B", "https://b", UUID.randomUUID(),
                "private-key","GZIP",encoded.size(),"checksum");
        var record = new CatalogRecord(UUID.randomUUID(),"path/файл.zip",UUID.randomUUID(),1,false,bytes.length,
                "application/zip", "source-checksum",List.of(replica),null);
        var admission = new ReadCatalog.Admission(record,replica,UUID.randomUUID());
        var useCase = mock(OpenBrowserLinkUseCase.class);
        var catalog = mock(ReadCatalog.class);
        UUID logicalRead = UUID.randomUUID();
        var telemetry = mock(io.geostore.region.adapter.scheduling.ReadTelemetry.class);
        when(useCase.execute("ticket")).thenReturn(new OpenBrowserLinkUseCase.Opened(
                admission,
                logicalRead,
                "A"
        ));
        RepresentationSource source = (key,range) -> new ByteArrayInputStream(encoded.toByteArray());
        var controller = new BrowserDownloadController(
                useCase,
                source,
                catalog,
                telemetry
        );
        var direct = new MockHttpServletResponse();
        controller.download("ticket","br, gzip",direct);
        assertThat(direct.getContentAsByteArray()).isEqualTo(encoded.toByteArray());
        assertThat(direct.getHeader("Content-Encoding")).isEqualTo("gzip");
        assertThat(direct.getHeader("Cache-Control")).isEqualTo("no-store");
        var plain = new MockHttpServletResponse();
        controller.download("ticket","gzip;q=0",plain);
        assertThat(plain.getContentAsByteArray()).isEqualTo(bytes);
        assertThat(plain.getHeader("Content-Encoding")).isNull();
        assertThat(plain.getContentType()).isEqualTo("application/zip");
        assertThatThrownBy(() -> controller.download("ticket","*;q=0",new MockHttpServletResponse()))
                .hasMessageContaining("406");
        verify(telemetry,times(2)).observeBrowser(
                record.revisionId(),
                logicalRead,
                "A"
        );
        verify(catalog,times(3)).release(admission.readId());
    }
}
