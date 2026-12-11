package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;
import java.util.UUID;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class SearchOperationsUseCase {
    private final OperationalHistory operationalHistory;

    public SearchOperationsUseCase(OperationalHistory operationalHistory) {
        this.operationalHistory = operationalHistory;
    }

    public List<OperationalHistory.Entry> execute(
            UUID actor,
            UUID bucket,
            String key,
            String region
    ) {
        return operationalHistory.search(
                actor,
                bucket,
                key,
                region
        );
    }
}
