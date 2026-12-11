package io.geostore.region.application.usecase.read;

import io.geostore.region.application.boundary.ReadAuthority;
import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.domain.model.CatalogRecord;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class ApplyCatalogRecordUseCase {
    private final ObjectMapper objectMapper;
    private final ReadCatalog readCatalog;
    private final ReadAuthority readAuthority;

    public ApplyCatalogRecordUseCase(
            ObjectMapper objectMapper,
            ReadCatalog readCatalog,
            ReadAuthority readAuthority
    ) {
        this.objectMapper = objectMapper;
        this.readCatalog = readCatalog;
        this.readAuthority = readAuthority;
    }

    public void execute(String json) {
        var record = objectMapper.readValue(json, CatalogRecord.class);
        readCatalog.apply(record);
        if (record.barrierId() != null) {
            readAuthority.acknowledge(record.barrierId(), record.catalogRevision());
        }
    }
}
