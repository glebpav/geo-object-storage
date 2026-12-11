package io.geostore.control.adapter.web;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class RegionIdentity {
    private final JdbcClient jdbcClient;

    public RegionIdentity(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public String region(Jwt jwt) {
        var clientId = jwt.getClaimAsString("client_id");
        if (clientId == null) {
            throw new AccessDeniedException("Missing regional client");
        }
        return jdbcClient
                .sql(
                        """
                        SELECT region_id FROM region_instance WHERE id=? AND client_id=?
                        """)
                .params(
                    UUID.fromString(jwt.getSubject()),
                    UUID.fromString(clientId)
                )
                .query(String.class)
                .optional()
                .orElseThrow(() -> new AccessDeniedException("Unregistered regional service"));
    }
}
