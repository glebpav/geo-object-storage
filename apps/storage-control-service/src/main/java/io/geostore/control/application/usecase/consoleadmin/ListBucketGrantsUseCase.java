package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;
import java.util.UUID;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ListBucketGrantsUseCase {
    private final OperationalHistory operationalHistory;

    public ListBucketGrantsUseCase(OperationalHistory operationalHistory) {
        this.operationalHistory = operationalHistory;
    }

    public List<OperationalHistory.Grant> execute(
            UUID actor,
            UUID bucket
    ) {
        return operationalHistory.grants(
                actor,
                bucket
        );
    }
}
