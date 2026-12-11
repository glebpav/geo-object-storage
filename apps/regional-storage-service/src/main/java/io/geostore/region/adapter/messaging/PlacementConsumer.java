package io.geostore.region.adapter.messaging;

import io.geostore.region.application.usecase.placement.ExecutePlacementStepUseCase;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.apache.kafka.clients.consumer.AcknowledgeType;
import org.apache.kafka.clients.consumer.KafkaShareConsumer;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class PlacementConsumer {
    private static final Logger log = LoggerFactory.getLogger(PlacementConsumer.class);
    private final KafkaShareConsumer<String, String> kafkaShareConsumer;
    private final ExecutePlacementStepUseCase executePlacementStepUseCase;
    private final ObjectMapper objectMapper;
    private final String regionId;
    private volatile boolean running;
    private Thread worker;

    public PlacementConsumer(
        ExecutePlacementStepUseCase executePlacementStepUseCase,
        ObjectMapper objectMapper,
        @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers,
        @Value("${REGION_ID}") String regionId
    ) {
        this.executePlacementStepUseCase = executePlacementStepUseCase;
        this.objectMapper = objectMapper;
        this.regionId = regionId;
        kafkaShareConsumer =
                new KafkaShareConsumer<>(
                    Map.of(
                        "bootstrap.servers",
                        bootstrapServers,
                        "group.id",
                        "placement.workers." + regionId,
                        "share.acknowledgement.mode",
                        "explicit",
                        "max.poll.records",
                        1
                    ),
                    new StringDeserializer(),
                    new StringDeserializer()
                );
    }

    @PostConstruct
    void start() {
        running = true;
        worker = Thread.ofPlatform().name("placement-" + regionId).start(this::consume);
    }

    private void consume() {
        try (kafkaShareConsumer) {
            kafkaShareConsumer.subscribe(List.of("storage.commands." + regionId));
            while (running) {
                try {
                    var batch = kafkaShareConsumer.poll(Duration.ofSeconds(1));
                    for (var record : batch) {
                        try {
                            UUID step =
                                    UUID.fromString(
                                            objectMapper
                                                    .readTree(record.value())
                                                    .get("stepId")
                                                    .asText());
                            executePlacementStepUseCase.execute(step);
                            kafkaShareConsumer.acknowledge(record);
                        } catch (Exception error) {
                            log.warn(
                                "Regional command {}:{} awaits retry ({})",
                                record.partition(),
                                record.offset(),
                                error.getClass().getSimpleName()
                            );
                            kafkaShareConsumer.acknowledge(
                                record,
                                AcknowledgeType.RELEASE
                            );
                            Thread.sleep(500);
                        }
                    }
                    if (!batch.isEmpty()) {
                        kafkaShareConsumer.commitSync(Duration.ofSeconds(5));
                    }
                } catch (WakeupException shutdown) {
                    if (running) {
                        throw shutdown;
                    }
                } catch (Exception error) {
                    if (running) {
                        log.warn(
                            "Regional command polling deferred ({})",
                            error.getClass().getSimpleName()
                        );
                        Thread.sleep(1000);
                    }
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    void stop() throws InterruptedException {
        running = false;
        kafkaShareConsumer.wakeup();
        worker.join(5000);
        if (worker.isAlive()) {
            worker.interrupt();
            worker.join(1000);
        }
    }
}
