package io.geostore.control.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.UUID;

@Component
class SystemBootstrap implements ApplicationRunner {
    private final JdbcClient jdbcClient;
    private final UUID bootstrapAdmin;
    private final String endpoints;
    private final String regionalClients;

    SystemBootstrap(
        JdbcClient jdbcClient,
        @Value("${BOOTSTRAP_ADMIN_ID}") UUID bootstrapAdmin,
        @Value("${REGION_ENDPOINTS}") String endpoints,
        @Value("${REGION_CLIENTS}") String regionalClients
    ) {
        this.jdbcClient = jdbcClient;
        this.bootstrapAdmin = bootstrapAdmin;
        this.endpoints = endpoints;
        this.regionalClients = regionalClients;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO system_grant VALUES (?,'CREATE_BUCKET') ON CONFLICT DO NOTHING
                        """)
                .param(bootstrapAdmin)
                .update();
        for (String permission :
                java.util.List.of(
                    "MANAGE_POLICY",
                    "MANAGE_ACCOUNTS",
                    "MANAGE_REGIONS"
                )) {
            jdbcClient
                    .sql("INSERT INTO system_grant VALUES (?,?) ON CONFLICT DO NOTHING")
                    .params(
                        bootstrapAdmin,
                        permission
                    )
                    .update();
        }
        for (String entry : endpoints.split(",")) {
            String[] pair = entry.split(
                "=",
                2
            );
            URI uri = URI.create(pair[1]);
            if (!"https".equals(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null) {
                throw new IllegalArgumentException("Invalid public region endpoint");
            }
            jdbcClient
                    .sql(
                            """
                            INSERT INTO region(id,endpoint,state,membership_revision)
                            VALUES (?,?,'SERVING',1) ON CONFLICT(id) DO NOTHING
                            """)
                    .params(
                        pair[0],
                        uri.toString()
                    )
                    .update();
        }
        for (String entry : regionalClients.split(",")) {
            String[] parts = entry.split(
                ":",
                3
            );
            jdbcClient
                    .sql(
                            """
                            INSERT INTO region_instance(id,client_id,region_id)
                            VALUES (?,?,?) ON CONFLICT(id) DO NOTHING
                            """)
                    .params(
                        UUID.fromString(parts[2]),
                        UUID.fromString(parts[1]),
                        parts[0]
                    )
                    .update();
        }
    }
}
