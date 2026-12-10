package com.diploma.storage.probes;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaShareConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

public final class ShareGroupProbe {
    private static final String BROKERS = "kafka-a:9092,kafka-b:9092,kafka-c:9092";
    private static final Duration WAIT = Duration.ofSeconds(100);

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            try (var victim = worker(args[1])) {
                victim.subscribe(List.of(args[0]));
                ConsumerRecord<String, String> record = receive(victim);
                Files.writeString(Path.of(args[2]), Long.toString(record.offset()));
                Thread.sleep(WAIT.multipliedBy(2));
            }
            return;
        }
        String id = UUID.randomUUID().toString();
        String topic = "probe.share." + id;
        String group = "probe.workers." + id;
        Path receipt = Files.createTempDirectory("geo-worker").resolve("acquired");
        try (var admin = Admin.create(Map.of("bootstrap.servers", BROKERS))) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 3))).all().get(30, TimeUnit.SECONDS);
            var resource = new ConfigResource(ConfigResource.Type.GROUP, group);
            var earliest = new AlterConfigOp(new ConfigEntry("share.auto.offset.reset", "earliest"),
                    AlterConfigOp.OpType.SET);
            admin.incrementalAlterConfigs(Map.of(resource, List.of(earliest))).all().get(30, TimeUnit.SECONDS);
            var properties = new Properties();
            properties.put("bootstrap.servers", BROKERS);
            properties.put("acks", "all");
            try (var producer = new KafkaProducer<>(properties, new StringSerializer(), new StringSerializer())) {
                producer.send(new ProducerRecord<>(topic, "job", id)).get(30, TimeUnit.SECONDS);
            }
            Process victim = new ProcessBuilder("java", "-Xmx96m", "-Dorg.slf4j.simpleLogger.defaultLogLevel=warn",
                    "-cp", System.getProperty("java.class.path"), ShareGroupProbe.class.getName(),
                    topic, group, receipt.toString()).inheritIO().start();
            try (var survivor = worker(group)) {
                Instant limit = Instant.now().plus(WAIT);
                while (!Files.exists(receipt) && victim.isAlive() && Instant.now().isBefore(limit)) {
                    Thread.sleep(200);
                }
                require(Files.exists(receipt), "first worker failed to acquire job");
                survivor.subscribe(List.of(topic));
                while (Instant.now().isBefore(limit)) {
                    require(survivor.poll(Duration.ofMillis(200)).isEmpty(), "record lock expired prematurely");
                    var members = admin.describeShareGroups(List.of(group)).all().get(10, TimeUnit.SECONDS)
                            .get(group).members();
                    if (members.size() == 2) {
                        break;
                    }
                }
                require(Instant.now().isBefore(limit), "two live workers in the same group");
                victim.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                var retried = receive(survivor);
                require(retried.value().equals(id) && retried.offset() == Long.parseLong(Files.readString(receipt))
                        && retried.deliveryCount().orElseThrow() >= 2, "redelivery of original unacknowledged job");
                survivor.acknowledge(retried);
                var committed = survivor.commitSync(Duration.ofSeconds(15));
                require(committed.values().stream().noneMatch(java.util.Optional::isPresent), "commit failed");
                System.out.printf("Share group OK: two members, one partition, deliveryCount=%s%n",
                        retried.deliveryCount().orElseThrow());
            } finally {
                victim.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                admin.deleteTopics(List.of(topic)).all().get(30, TimeUnit.SECONDS);
            }
        }
    }

    private static KafkaShareConsumer<String, String> worker(String group) {
        var properties = new Properties();
        properties.put("bootstrap.servers", BROKERS);
        properties.put("group.id", group);
        properties.put("share.acknowledgement.mode", "explicit");
        return new KafkaShareConsumer<>(properties, new StringDeserializer(), new StringDeserializer());
    }

    private static ConsumerRecord<String, String> receive(KafkaShareConsumer<String, String> worker) {
        Instant limit = Instant.now().plus(WAIT);
        while (Instant.now().isBefore(limit)) {
            var records = worker.poll(Duration.ofSeconds(1));
            if (!records.isEmpty()) {
                return records.iterator().next();
            }
        }
        throw new AssertionError("Timed out waiting for share-group record");
    }

    private static void require(
            boolean condition,
            String description
    ) {
        if (!condition) {
            throw new AssertionError(description);
        }
    }
}
