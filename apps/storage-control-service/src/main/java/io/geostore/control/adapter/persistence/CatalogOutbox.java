package io.geostore.control.adapter.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Component
public class CatalogOutbox {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public CatalogOutbox(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public void enqueue(
        String destination,
        String partitionKey,
        Object payload
    ) {
        jdbcClient
                .sql(
                        "INSERT INTO outbox(id,destination,partition_key,payload,created_at) VALUES"
                            + " (?,?,?,?,now())")
                .params(
                    UUID.randomUUID(),
                    destination,
                    partitionKey,
                    objectMapper.writeValueAsString(payload)
                )
                .update();
    }
}
