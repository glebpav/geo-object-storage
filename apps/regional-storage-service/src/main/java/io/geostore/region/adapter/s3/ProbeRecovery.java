package io.geostore.region.adapter.s3;

import io.geostore.region.application.boundary.ObjectStore;
import io.geostore.region.application.boundary.ProbeCleanup;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ProbeRecovery {
    private final ObjectStore objectStore;
    private final ProbeCleanup probeCleanup;

    public ProbeRecovery(
            ObjectStore objectStore,
            ProbeCleanup probeCleanup
    ) {
        this.objectStore = objectStore;
        this.probeCleanup = probeCleanup;
    }

    @Scheduled(fixedDelayString = "${storage.probe-cleanup-ms:60000}")
    public void sweep() {
        for (String key : probeCleanup.overdue()) {
            objectStore.remove(key);
            probeCleanup.finish(key);
        }
    }
}
