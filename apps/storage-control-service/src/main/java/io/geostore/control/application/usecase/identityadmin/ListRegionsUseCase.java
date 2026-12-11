package io.geostore.control.application.usecase.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ListRegionsUseCase {
    private final EnrollmentCatalog enrollmentCatalog;

    public ListRegionsUseCase(EnrollmentCatalog enrollmentCatalog) {
        this.enrollmentCatalog = enrollmentCatalog;
    }

    public List<EnrollmentCatalog.Region> execute(UUID actor) {
        enrollmentCatalog.requireRegionAdmin(actor);
        return enrollmentCatalog.regions();
    }
}
