package io.geostore.control.application.usecase.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class GetBucketReadModeUseCase {
    private final OperationalHistory operationalHistory;

    public GetBucketReadModeUseCase(OperationalHistory operationalHistory) {
        this.operationalHistory = operationalHistory;
    }

    public String execute(
            UUID actor,
            UUID bucket
    ) {
        return operationalHistory.mode(
                actor,
                bucket
        );
    }
}
