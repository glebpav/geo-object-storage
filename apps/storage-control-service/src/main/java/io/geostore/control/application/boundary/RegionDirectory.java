package io.geostore.control.application.boundary;

import java.util.List;

public interface RegionDirectory {
    record Region(String id, String endpoint) {}

    List<Region> servingRegions(List<String> preferredRegions);
}
