package io.geostore.region.application.usecase.read;

import io.geostore.region.application.boundary.ReadCatalog;
import io.geostore.region.domain.model.CatalogRecord;

import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;

@Service
public class ApplyCatalogRecordUseCase {
    private final ObjectMapper objectMapper;
    private final ReadCatalog readCatalog;

    public ApplyCatalogRecordUseCase(
        ObjectMapper objectMapper,
        ReadCatalog readCatalog
    ) {
        this.objectMapper = objectMapper;
        this.readCatalog = readCatalog;
    }

    public CatalogRecord execute(String json) {
        var record = objectMapper.readValue(
            json,
            CatalogRecord.class
        );
        readCatalog.apply(record);
        return record;
    }
}
