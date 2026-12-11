package io.geostore.control.domain.model;

public final class CatalogCommandConflict extends RuntimeException {
    public CatalogCommandConflict() {
        super("Different operation parameters");
    }
}
