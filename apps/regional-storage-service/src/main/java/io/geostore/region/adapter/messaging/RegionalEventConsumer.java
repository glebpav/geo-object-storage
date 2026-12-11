package io.geostore.region.adapter.messaging;

import io.geostore.region.adapter.recovery.CatalogReplay;
import io.geostore.region.adapter.recovery.RegionalGate;

import jakarta.annotation.PreDestroy;

import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@Component
class RegionalEventConsumer {
    private final KafkaConsumer<String, String> kafkaConsumer;
    private final RegionalGate regionalGate;
    private final CatalogReplay catalogReplay;
    private final TransactionTemplate transactionTemplate;

    RegionalEventConsumer(
        RegionalGate regionalGate,
        CatalogReplay catalogReplay,
        TransactionTemplate transactionTemplate,
        @Value("${spring.kafka.bootstrap-servers}") String brokers,
        @Value("${REGION_ID}") String regionId
    ) {
        this.regionalGate = regionalGate;
        this.catalogReplay = catalogReplay;
        this.transactionTemplate = transactionTemplate;
        kafkaConsumer =
                new KafkaConsumer<>(
                    Map.of(
                        "bootstrap.servers",
                        brokers,
                        "group.id",
                        "catalog." + regionId,
                        "enable.auto.commit",
                        false,
                        "auto.offset.reset",
                        "none",
                        "max.poll.records",
                        32
                    ),
                    new StringDeserializer(),
                    new StringDeserializer()
                );
        kafkaConsumer.subscribe(
            List.of(
                "bucket.permissions",
                "catalog.events"
            ),
            new ConsumerRebalanceListener() {
                    @Override
                    public void onPartitionsRevoked(
                            java.util.Collection<TopicPartition> partitions) {}

                    @Override
                    public void onPartitionsAssigned(
                            java.util.Collection<TopicPartition> partitions) {
                        var offsets = regionalGate.offsets();
                        for (var tp : partitions) {
                            var checkpoint =
                                    offsets.stream().filter(o -> matches(
                                        o,
                                        tp
                                    )).findFirst();
                            if (checkpoint.isPresent())
                                kafkaConsumer.seek(
                                    tp,
                                    checkpoint.get().next()
                                );
                            else {
                                // A newly added partition has no trusted starting position in this
                                // projection.
                                closeForSnapshot();
                                kafkaConsumer.seekToBeginning(List.of(tp));
                            }
                        }
                    }
                }
        );
    }

    private static boolean matches(
        RegionalGate.Offset o,
        TopicPartition tp
    ) {
        return o.topic().equals(tp.topic()) && o.partition() == tp.partition();
    }

    @Scheduled(fixedDelayString = "${catalog.poll-delay-ms:100}")
    public synchronized void consume() {
        var gate = regionalGate.status();
        if (gate.generation() == null) return;
        try {
            // Reconcile group positions after a snapshot or a rebalance. PostgreSQL owns the
            // applied offset.
            var offsets = regionalGate.offsets();
            for (var tp : kafkaConsumer.assignment()) {
                var checkpoint = offsets.stream().filter(offset -> matches(
                    offset,
                    tp
                )).findFirst();
                if (checkpoint.isEmpty()) {
                    closeForSnapshot();
                    return;
                }
                long next = checkpoint.get().next();
                if (kafkaConsumer.position(tp) != next) {
                    kafkaConsumer.seek(
                        tp,
                        next
                    );
                }
            }
            var records = kafkaConsumer.poll(Duration.ofMillis(150));
            for (var tp : records.partitions()) {
                for (var record : records.records(tp)) {
                    long next = catalogReplay.apply(record);
                    if (next != record.offset() + 1) {
                        kafkaConsumer.seek(
                            tp,
                            next
                        );
                        break;
                    }
                    kafkaConsumer.commitSync(Map.of(
                        tp,
                        new OffsetAndMetadata(next)
                    ));
                }
            }
        } catch (OffsetOutOfRangeException missing) {
            closeForSnapshot();
        }
    }

    private void closeForSnapshot() {
        transactionTemplate.executeWithoutResult(
                t -> {
                    if (regionalGate.takeCoordinatorLock()) regionalGate.disable();
                });
    }

    @PreDestroy
    synchronized void close() {
        kafkaConsumer.close(Duration.ofSeconds(5));
    }
}
