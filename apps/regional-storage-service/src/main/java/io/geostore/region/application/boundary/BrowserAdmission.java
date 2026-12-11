package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.BrowserGrant;

public interface BrowserAdmission {
    ReadCatalog.Admission admit(BrowserGrant grant);
}
