package io.geostore.control.adapter.identityadmin;

import io.geostore.control.application.boundary.identityadmin.RegionTaskChannels;

import jakarta.annotation.PreDestroy;

import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.TopicExistsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Provision the region's task channel before admission. Copy the deployment's durability from
 * model.jobs.
 */
@Component
public class RegionalCommandTopics implements RegionTaskChannels {
    private final Admin admin;

    public RegionalCommandTopics(@Value("${spring.kafka.bootstrap-servers}") String brokers) {
        admin =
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

    public void ensure(String region) {
        try {
            String name = "storage.commands." + region;
            var template = topic("model.jobs");
            var config = new ConfigResource(
                ConfigResource.Type.TOPIC,
                template.name()
            );
            var targetConfig = new ConfigResource(
                ConfigResource.Type.TOPIC,
                name
            );
            String minIsr =
                    admin.describeConfigs(List.of(config))
                            .all()
                            .get(
                                5,
                                TimeUnit.SECONDS
                            )
                            .get(config)
                            .get("min.insync.replicas")
                            .value();
            int partitions = template.partitions().size();
            short replication = (short) template.partitions().getFirst().replicas().size();
            try {
                admin.createTopics(
                                List.of(
                                        new NewTopic(
                                            name,
                                            partitions,
                                            replication
                                        )
                                                .configs(Map.of(
                                                    "min.insync.replicas",
                                                    minIsr
                                                ))))
                        .all()
                        .get(
                            5,
                            TimeUnit.SECONDS
                        );
            } catch (ExecutionException existing) {
                if (!(existing.getCause() instanceof TopicExistsException)) throw existing;
            }
            var actual = topic(name);
            if (actual.partitions().size() != partitions
                    || actual.partitions().stream()
                            .anyMatch(p -> p.replicas().size() != replication)) {
                throw new IllegalStateException(
                        "Regional command topic topology differs from deployment policy");
            }
            var group =
                    new ConfigResource(
                        ConfigResource.Type.GROUP,
                        "placement.workers." + region
                    );
            admin.incrementalAlterConfigs(
                            Map.of(
                                targetConfig,
                                List.of(
                                            new AlterConfigOp(
                                                new ConfigEntry(
                                                    "min.insync.replicas",
                                                    minIsr
                                                ),
                                                AlterConfigOp.OpType.SET
                                            )),
                                group,
                                List.of(
                                            new AlterConfigOp(
                                                new ConfigEntry(
                                                    "share.auto.offset.reset",
                                                    "earliest"
                                                ),
                                                AlterConfigOp.OpType.SET
                                            ))
                            ))
                    .all()
                    .get(
                        5,
                        TimeUnit.SECONDS
                    );
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                "Kafka provisioning interrupted",
                interrupted
            );
        } catch (ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new IllegalStateException(
                "Regional command topic unavailable",
                failure
            );
        }
    }

    private TopicDescription topic(String name)
            throws ExecutionException, java.util.concurrent.TimeoutException, InterruptedException {
        return admin.describeTopics(List.of(name))
                .allTopicNames()
                .get(
                    5,
                    TimeUnit.SECONDS
                )
                .get(name);
    }

    @PreDestroy
    public void close() {
        admin.close(Duration.ofSeconds(3));
    }
}
