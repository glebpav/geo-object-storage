package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.BrowserGrant;

public interface BrowserAccess {
    BrowserGrant verify(String ticket);
}
