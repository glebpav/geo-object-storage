package io.geostore.region.adapter.recovery;

import io.geostore.region.application.boundary.*;
import io.geostore.region.application.usecase.access.ApplyBucketGrantUseCase;
import io.geostore.region.application.usecase.read.ApplyCatalogRecordUseCase;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Component
public class CatalogReplay {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final ApplyCatalogRecordUseCase applyCatalogRecordUseCase;
    private final ReadAuthority readAuthority;
    private final ApplyBucketGrantUseCase applyBucketGrantUseCase;

    public CatalogReplay(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper,
        ApplyCatalogRecordUseCase applyCatalogRecordUseCase,
        ReadAuthority readAuthority,
        ApplyBucketGrantUseCase applyBucketGrantUseCase
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.applyCatalogRecordUseCase = applyCatalogRecordUseCase;
        this.readAuthority = readAuthority;
        this.applyBucketGrantUseCase = applyBucketGrantUseCase;
    }

    @Transactional
    public long apply(ConsumerRecord<String, String> record) {
        if (!jdbcClient
                .sql("SELECT pg_try_advisory_xact_lock_shared(80043191)")
                .query(Boolean.class)
                .single()) return record.offset();
        Long next =
                jdbcClient
                        .sql(
                                "SELECT next_offset FROM catalog_offset WHERE topic=? AND"
                                        + " partition_no=? FOR UPDATE")
                        .params(
                            record.topic(),
                            record.partition()
                        )
                        .query(Long.class)
                        .optional()
                        .orElse(null);
        if (next == null || next != record.offset()) return next == null ? record.offset() : next;
        UUID barrier;
        long revision;
        if ("catalog.events".equals(record.topic())) {
            var route = applyCatalogRecordUseCase.execute(record.value());
            barrier = route.barrierId();
            revision = route.catalogRevision();
        } else {
            var event = objectMapper.readValue(
                record.value(),
                PermissionsProjection.Event.class
            );
            applyBucketGrantUseCase.execute(event);
            barrier = event.barrierId();
            revision = event.revision();
        }
        if (barrier != null)
            jdbcClient
                    .sql("INSERT INTO recovery_ack VALUES (?,?) ON CONFLICT DO NOTHING")
                    .params(
                        barrier,
                        revision
                    )
                    .update();
        jdbcClient
                .sql("UPDATE catalog_offset SET next_offset=? WHERE topic=? AND partition_no=?")
                .params(
                    next + 1,
                    record.topic(),
                    record.partition()
                )
                .update();
        return next + 1;
    }

    private record Ack(UUID barrierId, long revision) {}

    @Scheduled(fixedDelayString = "${recovery.ack-ms:250}")
    public void acknowledgeCommitted() {
        var owed =
                jdbcClient
                        .sql(
                                "SELECT barrier_id,revision FROM recovery_ack ORDER BY barrier_id"
                                        + " LIMIT 100")
                        .query(Ack.class)
                        .list();
        for (var ack : owed) {
            readAuthority.acknowledge(
                ack.barrierId(),
                ack.revision()
            );
            jdbcClient
                    .sql("DELETE FROM recovery_ack WHERE barrier_id=?")
                    .param(ack.barrierId())
                    .update();
        }
    }
}
