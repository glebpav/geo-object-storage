package io.geostore.region.adapter.recovery;

import io.geostore.region.adapter.control.ControlClient;

import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Component
public class RecoveryRunner implements AutoCloseable {
    private final RegionalGate regionalGate;
    private final ControlClient controlClient;
    private final Admin admin;
    private static final List<String> TOPICS = List.of(
        "catalog.events",
        "bucket.permissions"
    );
    private List<RegionalGate.Offset> catchUpTo;
    private UUID catchingGeneration;
    private String lastUnmatchedManifest;
    private java.time.Instant mismatchSince;

    public RecoveryRunner(
        RegionalGate regionalGate,
        ControlClient controlClient,
        @Value("${spring.kafka.bootstrap-servers}") String brokers
    ) {
        this.regionalGate = regionalGate;
        this.controlClient = controlClient;
        this.admin =
                Admin.create(
                        Map.of(
                            "bootstrap.servers",
                            brokers,
                            "default.api.timeout.ms",
                            5000,
                            "request.timeout.ms",
                            4000
                        ));
    }

    record Proof(UUID generation, String manifest) {}

    record Admission(boolean admitted, long membershipRevision) {}

    @Scheduled(fixedDelayString = "${recovery.poll-ms:1000}")
    @Transactional
    public void recover() throws Exception {
        if (regionalGate.serving()) {
            regionalGate.heartbeat();
            return;
        }
        if (!regionalGate.takeCoordinatorLock()) return;
        var gate = regionalGate.status();
        var partitions = partitions();
        var beginning = positions(
            partitions,
            OffsetSpec.earliest()
        );
        var local = regionalGate.offsets();
        if (gate.generation() == null || !covers(
            local,
            beginning
        )) {
            // Persist closure in the caller transaction before asking the authority to exclude any
            // serving member.
            if (!"CLOSED".equals(gate.state())) {
                regionalGate.disable();
                return;
            }
            var start = positions(
                partitions,
                OffsetSpec.latest()
            );
            var snapshot =
                    controlClient
                            .api()
                            .post()
                            .uri("/internal/v1/recovery/snapshot")
                            .retrieve()
                            .body(RegionalGate.Snapshot.class);
            regionalGate.install(
                Objects.requireNonNull(snapshot),
                start
            );
            catchingGeneration = null;
            lastUnmatchedManifest = null;
            return;
        }
        if (!gate.generation().equals(catchingGeneration)) {
            catchUpTo = positions(
                partitions,
                OffsetSpec.latest()
            );
            catchingGeneration = gate.generation();
        }
        if (!covers(
            local,
            catchUpTo
        )) return;
        String manifest = regionalGate.manifest();
        var admission =
                controlClient
                        .api()
                        .post()
                        .uri("/internal/v1/recovery/admission")
                        .body(new Proof(
                            gate.generation(),
                            manifest
                        ))
                        .retrieve()
                        .body(Admission.class);
        if (admission == null) return;
        if (admission.admitted()) {
            lastUnmatchedManifest = null;
            regionalGate.admit(
                gate.generation(),
                admission.membershipRevision()
            );
        } else if (admission.membershipRevision() < 0) {
            regionalGate.disable();
        } else if (!manifest.equals(lastUnmatchedManifest)) {
            lastUnmatchedManifest = manifest;
            mismatchSince = java.time.Instant.now();
        } else if (!regionalGate.hasLivePeer()
                && java.time.Instant.now().isAfter(mismatchSince.plusSeconds(30))) {
            // A retained group position can outlive the projection it described. A fresh snapshot
            // also repairs this case.
            regionalGate.disable();
            lastUnmatchedManifest = null;
        }
    }

    private Collection<TopicPartition> partitions() throws Exception {
        var result = new ArrayList<TopicPartition>();
        var descriptions = admin.describeTopics(TOPICS).allTopicNames().get(
            5,
            TimeUnit.SECONDS
        );
        for (var name : TOPICS)
            for (var info : descriptions.get(name).partitions())
                result.add(new TopicPartition(
                    name,
                    info.partition()
                ));
        return result;
    }

    private List<RegionalGate.Offset> positions(
        Collection<TopicPartition> partitions,
        OffsetSpec boundary
    ) throws Exception {
        var queries = new HashMap<TopicPartition, OffsetSpec>();
        partitions.forEach(tp -> queries.put(
            tp,
            boundary
        ));
        return admin.listOffsets(queries).all().get(
            5,
            TimeUnit.SECONDS
        ).entrySet().stream()
                .map(
                        e ->
                                new RegionalGate.Offset(
                                    e.getKey().topic(),
                                    e.getKey().partition(),
                                    e.getValue().offset()
                                ))
                .toList();
    }

    private boolean covers(
        List<RegionalGate.Offset> actual,
        List<RegionalGate.Offset> expected
    ) {
        return expected.stream()
                .allMatch(
                        e ->
                                actual.stream()
                                        .anyMatch(
                                                a ->
                                                        a.topic().equals(e.topic())
                                                                && a.partition() == e.partition()
                                                                && a.next() >= e.next()));
    }

    @Override
    public void close() {
        admin.close(Duration.ofSeconds(3));
    }
}
