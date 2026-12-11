package io.geostore.identity.adapter.persistence;

import io.geostore.identity.application.boundary.ClientRegistry;
import io.geostore.identity.domain.ClientAccount;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcClientRegistry implements ClientRegistry {
    private static final String SELECT_ACCOUNTS =
            """
            SELECT c.id,c.principal_id,p.display_name,p.kind,c.audience,cc.id AS credential,cc.disabled
            FROM oauth_client c JOIN identity_principal p ON c.principal_id=p.id
            LEFT JOIN client_credential cc ON cc.client_id=c.id
            """;
    private final JdbcClient jdbcClient;

    public JdbcClientRegistry(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void lock(UUID id) {
        jdbcClient
                .sql("SELECT pg_advisory_xact_lock(?)")
                .param(id.getMostSignificantBits() ^ id.getLeastSignificantBits())
                .query((rs, row) -> true)
                .single();
    }

    @Override
    public Optional<ClientAccount> registered(UUID id) {
        return collect(jdbcClient.sql(SELECT_ACCOUNTS + " WHERE c.registration_id=?").param(id))
                .stream()
                .findFirst();
    }

    @Override
    public boolean exists(UUID clientId) {
        return jdbcClient
                .sql("SELECT 1 FROM oauth_client WHERE id=? AND principal_id IS NOT NULL")
                .param(clientId)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    @Override
    public void register(
        UUID clientId,
        UUID subjectId,
        Registration registration
    ) {
        jdbcClient
                .sql("INSERT INTO identity_principal(id,kind,display_name) VALUES (?,?,?)")
                .params(
                    subjectId,
                    registration.kind(),
                    registration.displayName()
                )
                .update();
        jdbcClient
                .sql(
                        "INSERT INTO oauth_client(id,principal_id,audience,registration_id) VALUES"
                                + " (?,?,?,?)")
                .params(
                    clientId,
                    subjectId,
                    registration.audience(),
                    registration.registrationId()
                )
                .update();
    }

    @Override
    public UUID addCredential(
        UUID clientId,
        String hash
    ) {
        UUID id = UUID.randomUUID();
        jdbcClient
                .sql("INSERT INTO client_credential(id,client_id,secret_hash) VALUES (?,?,?)")
                .params(
                    id,
                    clientId,
                    hash
                )
                .update();
        return id;
    }

    @Override
    public boolean issueCredential(
        UUID clientId,
        UUID id,
        String hash
    ) {
        return jdbcClient
                        .sql(
                                "INSERT INTO client_credential(id,client_id,secret_hash) VALUES"
                                        + " (?,?,?) ON CONFLICT(id) DO NOTHING")
                        .params(
                            id,
                            clientId,
                            hash
                        )
                        .update()
                == 1;
    }

    @Override
    public boolean disableCredential(
        UUID clientId,
        UUID credentialId
    ) {
        return jdbcClient
                        .sql(
                                "UPDATE client_credential SET disabled=true WHERE id=? AND"
                                        + " client_id=? AND NOT disabled")
                        .params(
                            credentialId,
                            clientId
                        )
                        .update()
                == 1;
    }

    @Override
    public List<ClientAccount> accounts() {
        return collect(jdbcClient.sql(SELECT_ACCOUNTS + " ORDER BY p.display_name,c.id,cc.id"));
    }

    private List<ClientAccount> collect(JdbcClient.StatementSpec statement) {
        return statement.query(
                rs -> {
                    var accounts = new LinkedHashMap<UUID, ClientAccount>();
                    while (rs.next()) {
                        UUID id = rs.getObject(
                            "id",
                            UUID.class
                        );
                        var account = accounts.get(id);
                        if (account == null) {
                            account =
                                    new ClientAccount(
                                        id,
                                        rs.getObject(
                                            "principal_id",
                                            UUID.class
                                        ),
                                        rs.getString("display_name"),
                                        rs.getString("kind"),
                                        rs.getString("audience"),
                                        new ArrayList<>()
                                    );
                            accounts.put(
                                id,
                                account
                            );
                        }
                        UUID credential = rs.getObject(
                            "credential",
                            UUID.class
                        );
                        if (credential != null)
                            account.credentials()
                                    .add(
                                            new ClientAccount.Credential(
                                                credential,
                                                rs.getBoolean("disabled")
                                            ));
                    }
                    return List.copyOf(accounts.values());
                });
    }
}
