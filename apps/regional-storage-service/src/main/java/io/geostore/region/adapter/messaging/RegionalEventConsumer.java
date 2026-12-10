package io.geostore.region.adapter.messaging;

import io.geostore.region.application.usecase.access.ApplyBucketGrantUseCase;
import io.geostore.region.application.boundary.PermissionsProjection;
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
    private final ApplyBucketGrantUseCase applyBucketGrantUseCase;
    private final ObjectMapper objectMapper;
    private final KafkaConsumer<String,String> kafkaConsumer;

    RegionalEventConsumer(
            ApplyBucketGrantUseCase applyBucketGrantUseCase,
            ObjectMapper objectMapper,
            @Value("${spring.kafka.bootstrap-servers}") String brokers,
            @Value("${REGION_ID}") String regionId
    ) {
        this.applyBucketGrantUseCase = applyBucketGrantUseCase;
        this.objectMapper = objectMapper;
        kafkaConsumer = new KafkaConsumer<>(Map.of(
                "bootstrap.servers", brokers,
                "group.id", "catalog." + regionId,
                "enable.auto.commit", false,
                "auto.offset.reset", "earliest",
                "max.poll.records", 1
        ), new StringDeserializer(), new StringDeserializer());
        kafkaConsumer.subscribe(List.of("bucket.permissions"));
    }

    @Scheduled(fixedDelayString = "${catalog.poll-delay-ms:100}")
    public synchronized void consume() {
        var records = kafkaConsumer.poll(Duration.ofMillis(200));
        for (var record : records) {
            try {
                var event = objectMapper.readValue(record.value(), PermissionsProjection.Event.class);
                applyBucketGrantUseCase.execute(event);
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
