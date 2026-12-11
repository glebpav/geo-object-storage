package com.diploma.storage.probes;

import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.serialization.*;

public class BrokerFailureProbe {
    private static final String BROKERS = "kafka-b:9092,kafka-c:9092";

    public static void main(String[] args) throws Exception {
        String id = args[0];
        int sequence = Integer.parseInt(args[1]);
        String events = "ha.events." + id;
        String jobs = "ha.jobs." + id;
        String catalog = "ha.catalog." + id;
        String workers = "ha.workers." + id;
        long deadline = System.nanoTime() + Duration.ofSeconds(100).toNanos();
        try (var admin = Admin.create(Map.of("bootstrap.servers",BROKERS))) {
            if (sequence == 1) {
                var replicas = Map.of(0,List.of(1,2,3));
                var settings = Map.of("min.insync.replicas","2");
                admin.createTopics(List.of(new NewTopic(events,replicas).configs(settings),
                        new NewTopic(jobs,replicas).configs(settings))).all().get(30,TimeUnit.SECONDS);
                admin.incrementalAlterConfigs(Map.of(new ConfigResource(ConfigResource.Type.GROUP,workers),
                        List.of(new AlterConfigOp(new ConfigEntry("share.auto.offset.reset","earliest"),
                                AlterConfigOp.OpType.SET)))).all().get(30,TimeUnit.SECONDS);
            }
            int expectedIsr = sequence == 2 ? 2 : 3;
            while (true) {
                var partition = admin.describeTopics(List.of(events)).allTopicNames().get(10,TimeUnit.SECONDS)
                        .get(events).partitions().getFirst();
                if (partition.isr().size() == expectedIsr && partition.leader() != null
                        && (sequence != 2 || partition.leader().id() != 1)) {
                    System.out.println("Round "+sequence+" leader="+partition.leader().id()+" ISR="+
                            partition.isr().stream().map(node -> node.id()).toList());
                    break;
                }
                if (System.nanoTime() > deadline) throw new AssertionError("ISR did not converge");
                Thread.sleep(250);
            }
        }
        String marker = Integer.toString(sequence);
        try (var producer = new KafkaProducer<>(Map.of("bootstrap.servers",BROKERS,"acks","all"),
                new StringSerializer(),new StringSerializer())) {
            for (String topic : List.of(events,jobs)) {
                var receipt = producer.send(new ProducerRecord<>(topic,0,"key",marker)).get(30,TimeUnit.SECONDS);
                if (receipt.offset() != sequence-1) throw new AssertionError("Unexpected producer offset");
            }
        }
        try (var consumer = new KafkaConsumer<>(Map.of("bootstrap.servers",BROKERS,"group.id",catalog,
                "auto.offset.reset","earliest","enable.auto.commit",false),new StringDeserializer(),new StringDeserializer())) {
            consumer.subscribe(List.of(events));
            while (true) {
                var records = consumer.poll(Duration.ofSeconds(1));
                if (!records.isEmpty()) {
                    if (records.count()!=1 || !marker.equals(records.iterator().next().value())) {
                        throw new AssertionError("Catalog cursor did not resume at the new event");
                    }
                    consumer.commitSync();
                    break;
                }
                if (System.nanoTime()>deadline) throw new AssertionError("Catalog timed out");
            }
        }
        try (var worker = new KafkaShareConsumer<>(Map.of("bootstrap.servers",BROKERS,"group.id",workers,
                "share.acknowledgement.mode","explicit"),new StringDeserializer(),new StringDeserializer())) {
            worker.subscribe(List.of(jobs));
            while (true) {
                var records=worker.poll(Duration.ofSeconds(1));
                if (!records.isEmpty()) {
                    var record = records.iterator().next();
                    if (records.count()!=1 || !marker.equals(record.value())) throw new AssertionError("Work record replayed");
                    worker.acknowledge(record);
                    var acknowledgements=worker.commitSync();
                    if (acknowledgements.values().stream().anyMatch(Optional::isPresent)) throw new AssertionError("Missing ACK");
                    break;
                }
                if (System.nanoTime()>deadline) throw new AssertionError("Worker timed out");
            }
        }
        System.out.println("Both consumer groups processed only sequence "+sequence+"; acks=all.");
    }
}
