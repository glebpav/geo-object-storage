package io.geostore.identity.adapter.persistence;

import io.geostore.identity.application.boundary.GrantRepository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcGrantRepository implements GrantRepository {
    private final JdbcClient jdbcClient;

    public JdbcGrantRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Optional<Client> findClient(UUID client) {
        return jdbcClient
                .sql(
                        """
                        SELECT c.id, c.principal_id AS subject, c.audience, c.redirect_uri
                        FROM oauth_client c LEFT JOIN identity_principal p ON p.id=c.principal_id
                        WHERE c.id=? AND c.enabled AND (c.principal_id IS NULL OR p.enabled)
                        """)
                .param(client)
                .query(Client.class)
                .optional();
    }

    @Override
    public Optional<UUID> findUser(String login) {
        return jdbcClient
                .sql(
                        """
                        SELECT p.id FROM user_login u JOIN identity_principal p ON u.principal_id=p.id
                        WHERE p.enabled AND u.login=?
                        """)
                .param(login)
                .query(UUID.class)
                .optional();
    }

    @Override
    public List<String> activeSecrets(UUID client) {
        return jdbcClient
                .sql("SELECT secret_hash FROM client_credential WHERE client_id=? AND NOT disabled")
                .param(client)
                .query(String.class)
                .list();
    }

    @Override
    public void saveCode(
        String digest,
        Code code,
        Instant expiresAt
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO authorization_code(digest,subject_id,client_id,audience,redirect_uri,challenge,expires_at)
                        VALUES (?,?,?,?,?,?,?)
                        """)
                .params(
                    digest,
                    code.subject(),
                    code.client(),
                    code.audience(),
                    code.redirectUri(),
                    code.challenge(),
                    Timestamp.from(expiresAt)
                )
                .update();
    }

    @Override
    public Optional<Code> consumeCode(String digest) {
        return jdbcClient
                .sql(
                        """
                        DELETE FROM authorization_code a USING identity_principal p, oauth_client c
                        WHERE a.digest=? AND a.expires_at>now() AND a.subject_id=p.id AND p.enabled
                        AND c.id=a.client_id AND c.enabled
                        RETURNING a.subject_id AS subject, a.client_id AS client, a.audience, a.redirect_uri, a.challenge
                        """)
                .param(digest)
                .query(Code.class)
                .optional();
    }

    @Override
    public void createSession(
        UUID session,
        UUID subject,
        UUID client,
        String audience,
        Instant expiresAt
    ) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO refresh_session(id, subject_id, client_id, audience, expires_at) VALUES (?,?,?,?,?)
                        """)
                .params(
                    session,
                    subject,
                    client,
                    audience,
                    Timestamp.from(expiresAt)
                )
                .update();
    }

    @Override
    public void addRefresh(
        UUID session,
        String digest
    ) {
        jdbcClient
                .sql("INSERT INTO refresh_credential(session_id,digest) VALUES (?,?)")
                .params(
                    session,
                    digest
                )
                .update();
    }

    @Override
    public Optional<Session> lockRefresh(String digest) {
        return jdbcClient
                .sql(
                        """
                        SELECT s.id, s.subject_id AS subject, s.client_id AS client, s.audience, r.consumed, s.revoked
                        FROM refresh_session s JOIN refresh_credential r ON s.id=r.session_id
                        JOIN identity_principal p ON p.id=s.subject_id JOIN oauth_client c ON c.id=s.client_id
                        WHERE r.digest=? AND s.expires_at>now() AND p.enabled AND c.enabled
                        FOR UPDATE OF s,r
                        """)
                .param(digest)
                .query(Session.class)
                .optional();
    }

    @Override
    public void consumeRefresh(String digest) {
        jdbcClient
                .sql("UPDATE refresh_credential SET consumed=true WHERE digest=?")
                .param(digest)
                .update();
    }

    @Override
    public void revokeSession(UUID session) {
        jdbcClient
                .sql("UPDATE refresh_session SET revoked=true WHERE id=?")
                .param(session)
                .update();
    }
}
