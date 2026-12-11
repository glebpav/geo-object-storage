package io.geostore.control.adapter.messaging;

import jakarta.annotation.PreDestroy;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
class OutboxPublisher {
    private record Message(UUID id, String destination, String partitionKey, String payload) {}

    private final JdbcClient jdbcClient;
    private final String brokers;
    private KafkaProducer<String, String> kafkaProducer;

    OutboxPublisher(
        JdbcClient jdbcClient,
        @Value("${spring.kafka.bootstrap-servers}") String brokers
    ) {
        this.jdbcClient = jdbcClient;
        this.brokers = brokers;
        this.kafkaProducer = producer();
    }

    private KafkaProducer<String, String> producer() {
        return new KafkaProducer<>(
            Map.of(
                "bootstrap.servers",
                brokers,
                "acks",
                "all",
                "delivery.timeout.ms",
                12000,
                "request.timeout.ms",
                8000,
                "max.block.ms",
                8000
            ),
            new StringSerializer(),
            new StringSerializer()
        );
    }

    @Scheduled(fixedDelayString = "${outbox.interval-ms:200}")
    @Transactional(rollbackFor = Exception.class)
    public synchronized void publish() throws Exception {
        var batch =
                jdbcClient
                        .sql(
                                """
                                SELECT id,destination,partition_key AS "partitionKey",payload FROM outbox
                                WHERE published_at IS NULL ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                                """)
                        .query(Message.class)
                        .list();
        for (Message message : batch) {
            try {
                kafkaProducer
                        .send(
                                new ProducerRecord<>(
                                    message.destination(),
                                    message.partitionKey(),
                                    message.payload()
                                ))
                        .get(
                            15,
                            TimeUnit.SECONDS
                        );
            } catch (Exception failure) {
                kafkaProducer.close(Duration.ZERO);
                kafkaProducer = producer();
                throw failure;
            }
            jdbcClient
                    .sql("UPDATE outbox SET published_at=now() WHERE id=?")
                    .param(message.id())
                    .update();
        }
    }

    @PreDestroy
    synchronized void close() {
        kafkaProducer.close(Duration.ofSeconds(5));
    }
}
