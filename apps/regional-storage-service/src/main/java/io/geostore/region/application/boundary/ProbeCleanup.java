package io.geostore.region.application.boundary;

import java.util.List;

public interface ProbeCleanup {
    void reserve(String key);
    void finish(String key);
    List<String> overdue();
}
