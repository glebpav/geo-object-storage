package io.geostore.region.adapter.messaging;

import io.geostore.region.application.usecase.access.ApplyBucketGrantUseCase;
import io.geostore.region.application.boundary.PermissionsProjection;
import io.geostore.region.application.usecase.read.ApplyCatalogRecordUseCase;
import io.geostore.region.application.boundary.ReadAuthority;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class RegionalEventConsumer {
    private final ReadAuthority readAuthority;
    private final ApplyBucketGrantUseCase applyBucketGrantUseCase;
    private final ApplyCatalogRecordUseCase applyCatalogRecordUseCase;
    private final ObjectMapper objectMapper;
    private final KafkaConsumer<String,String> kafkaConsumer;

    RegionalEventConsumer(
            ReadAuthority readAuthority,
            ApplyBucketGrantUseCase applyBucketGrantUseCase,
            ApplyCatalogRecordUseCase applyCatalogRecordUseCase,
            ObjectMapper objectMapper,
            @Value("${spring.kafka.bootstrap-servers}") String brokers,
            @Value("${REGION_ID}") String regionId
    ) {
        this.readAuthority = readAuthority;
        this.applyBucketGrantUseCase = applyBucketGrantUseCase;
        this.applyCatalogRecordUseCase = applyCatalogRecordUseCase;
        this.objectMapper = objectMapper;
        kafkaConsumer = new KafkaConsumer<>(Map.of(
                "bootstrap.servers", brokers,
                "group.id", "catalog." + regionId,
                "enable.auto.commit", false,
                "auto.offset.reset", "earliest",
                "max.poll.records", 1
        ), new StringDeserializer(), new StringDeserializer());
        kafkaConsumer.subscribe(List.of("bucket.permissions", "catalog.events"));
    }

    @Scheduled(fixedDelayString = "${catalog.poll-delay-ms:100}")
    public synchronized void consume() {
        var records = kafkaConsumer.poll(Duration.ofMillis(200));
        for (var record : records) {
            try {
                if (record.topic().equals("catalog.events")) {
                    applyCatalogRecordUseCase.execute(record.value());
                } else {
                    var event = objectMapper.readValue(record.value(), PermissionsProjection.Event.class);
                    applyBucketGrantUseCase.execute(event);
                    if (event.barrierId() != null) {
                        readAuthority.acknowledge(event.barrierId(),event.revision());
                    }
                }
                kafkaConsumer.commitSync();
            } catch (RuntimeException error) {
                kafkaConsumer.seek(new TopicPartition(record.topic(), record.partition()), record.offset());
                throw error;
            }
        }
    }

    @PreDestroy
    synchronized void close() {
        kafkaConsumer.close(Duration.ofSeconds(5));
    }
}
