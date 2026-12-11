package io.geostore.identity.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import java.util.UUID;

@Component
public class SeedIdentity implements ApplicationRunner {
    private final JdbcClient jdbcClient;
    private final PasswordEncoder passwordEncoder;
    private final IdentitySettings identitySettings;

    public SeedIdentity(
        JdbcClient jdbcClient,
        PasswordEncoder passwordEncoder,
        IdentitySettings identitySettings
    ) {
        this.jdbcClient = jdbcClient;
        this.passwordEncoder = passwordEncoder;
        this.identitySettings = identitySettings;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) throws Exception {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(9165323)").query((rs, row) -> true).single();
        insertPrincipal(
            identitySettings.adminId(),
            "USER",
            identitySettings.adminLogin()
        );
        String initialPassword = Files.readString(identitySettings.passwordFile()).stripTrailing();
        if (initialPassword.length() < 12)
            throw new IllegalArgumentException("Initial password is too short");
        if (jdbcClient
                .sql("SELECT 1 FROM user_login WHERE principal_id=?")
                .param(identitySettings.adminId())
                .query(Integer.class)
                .optional()
                .isEmpty()) {
            jdbcClient
                    .sql("INSERT INTO user_login(principal_id,login,password_hash) VALUES (?,?,?)")
                    .params(
                        identitySettings.adminId(),
                        identitySettings.adminLogin(),
                        passwordEncoder.encode(initialPassword)
                    )
                    .update();
        }
        publicClient(
            IdentitySettings.CONSOLE,
            identitySettings.consoleOrigin().resolve("/callback").toString()
        );
        publicClient(
            IdentitySettings.SDK,
            identitySettings.sdkRedirect().toString()
        );
        for (String line : Files.readAllLines(identitySettings.seedClientsFile())) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            String[] row = line.split(
                "\t",
                -1
            );
            if (row.length != 4
                    || row[3].length() < 20
                    || !Set.of(
                        "geo-storage",
                        "geo-internal",
                        "geo-identity"
                    ).contains(row[2])) {
                throw new IllegalArgumentException("Invalid bootstrap client row");
            }
            String client = UUID.fromString(row[0]).toString();
            UUID subject = UUID.fromString(row[1]);
            insertPrincipal(
                subject,
                "SERVICE",
                client
            );
            jdbcClient
                    .sql(
                            """
                            INSERT INTO oauth_client(id,principal_id,audience) VALUES (?,?,?)
                            ON CONFLICT(id) DO NOTHING
                            """)
                    .params(
                        UUID.fromString(client),
                        subject,
                        row[2]
                    )
                    .update();
            UUID credential =
                    UUID.nameUUIDFromBytes(
                            ("bootstrap:" + client).getBytes(StandardCharsets.UTF_8));
            if (jdbcClient
                    .sql("SELECT 1 FROM client_credential WHERE id=?")
                    .param(credential)
                    .query(Integer.class)
                    .optional()
                    .isEmpty()) {
                jdbcClient
                        .sql(
                                "INSERT INTO client_credential(id,client_id,secret_hash) VALUES"
                                    + " (?,?,?)")
                        .params(
                            credential,
                            UUID.fromString(client),
                            passwordEncoder.encode(row[3])
                        )
                        .update();
            }
        }
    }

    private void publicClient(
        UUID client,
        String redirect
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO oauth_client(id,redirect_uri,audience) VALUES (?,?,'geo-storage')
                        ON CONFLICT(id) DO UPDATE SET redirect_uri=EXCLUDED.redirect_uri
                        WHERE oauth_client.principal_id IS NULL
                        """)
                .params(
                    client,
                    redirect
                )
                .update();
    }

    private void insertPrincipal(
        UUID id,
        String kind,
        String name
    ) {
        jdbcClient
                .sql(
                        "INSERT INTO identity_principal(id,kind,display_name) VALUES (?,?,?) ON"
                            + " CONFLICT(id) DO NOTHING")
                .params(
                    id,
                    kind,
                    name
                )
                .update();
    }
}
