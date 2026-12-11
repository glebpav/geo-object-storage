package io.geostore.region.domain.model;

public class PlacementFenced extends RuntimeException {
    public PlacementFenced() {
        super("Placement attempt was fenced");
    }
}
