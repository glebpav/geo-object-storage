package io.geostore.policy.adapter.kafka;

import io.geostore.policy.application.usecase.EvaluateRevisionUseCase;
import org.apache.kafka.clients.consumer.AcknowledgeType;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaShareConsumer;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

public final class EvaluationJobConsumer implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(EvaluationJobConsumer.class);
    private final EvaluateRevisionUseCase evaluateRevisionUseCase;
    private final ObjectMapper objectMapper;
    private final String bootstrapServers;
    private volatile boolean running;
    private volatile KafkaShareConsumer<String, String> kafkaShareConsumer;
    private Thread thread;

    public EvaluationJobConsumer(
        EvaluateRevisionUseCase evaluateRevisionUseCase,
        ObjectMapper objectMapper,
        String bootstrapServers
    ) {
        this.evaluateRevisionUseCase = evaluateRevisionUseCase;
        this.objectMapper = objectMapper;
        this.bootstrapServers = bootstrapServers;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = Thread.ofPlatform().name("model-worker").start(this::consume);
    }

    private void consume() {
        var config = new Properties();
        config.put(
            ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
            bootstrapServers
        );
        config.put(
            ConsumerConfig.GROUP_ID_CONFIG,
            "model.workers"
        );
        config.put(
            ConsumerConfig.MAX_POLL_RECORDS_CONFIG,
            "1"
        );
        config.put(
            "share.acknowledgement.mode",
            "explicit"
        );
        while (running) {
            try (var consumer = new KafkaShareConsumer<>(
                config,
                new StringDeserializer(),
                new StringDeserializer()
            )) {
                kafkaShareConsumer = consumer;
                consumer.subscribe(List.of("model.jobs"));
                while (running) {
                    var records = consumer.poll(Duration.ofSeconds(1));
                    for (var record : records) {
                        var outcome = process(record);
                        consumer.acknowledge(
                            record,
                            outcome
                        );
                        var committed = consumer.commitSync(Duration.ofSeconds(5));
                        if (committed.values().stream().anyMatch(java.util.Optional::isPresent)
                                || outcome == AcknowledgeType.RELEASE) {
                            pause();
                        }
                    }
                }
            } catch (WakeupException e) {
                if (running) {
                    LOG.warn("Share consumer interrupted; rejoining model.workers");
                }
            } catch (RuntimeException e) {
                LOG.warn(
                    "Share consumer unavailable ({})",
                    e.getClass().getSimpleName()
                );
                pause();
            } finally {
                kafkaShareConsumer = null;
            }
        }
    }

    private AcknowledgeType process(ConsumerRecord<String, String> record) {
        UUID jobId;
        try {
            jobId = UUID.fromString(objectMapper.readTree(record.value()).path("jobId").asString(""));
        } catch (IllegalArgumentException | JacksonException e) {
            LOG.error(
                "Invalid model.jobs envelope at partition {}, offset {}",
                record.partition(),
                record.offset()
            );
            return AcknowledgeType.REJECT;
        }
        try {
            evaluateRevisionUseCase.execute(jobId);
            return AcknowledgeType.ACCEPT;
        } catch (RuntimeException e) {
            LOG.warn(
                "Evaluation {} awaiting retry ({})",
                jobId,
                e.getClass().getSimpleName()
            );
            return AcknowledgeType.RELEASE;
        }
    }

    private void pause() {
        if (running) {
            java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofSeconds(1).toNanos());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public synchronized void stop() {
        running = false;
        var active = kafkaShareConsumer;
        if (active != null) {
            active.wakeup();
        }
        if (thread != null) {
            java.util.concurrent.locks.LockSupport.unpark(thread);
            try {
                thread.join(Duration.ofSeconds(15));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
