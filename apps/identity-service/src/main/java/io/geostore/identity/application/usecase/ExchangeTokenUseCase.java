package io.geostore.identity.application.usecase;

import io.geostore.identity.application.boundary.GrantRepository;
import io.geostore.identity.application.boundary.TokenIssuer;
import io.geostore.identity.domain.OAuthFailure;
import io.geostore.identity.domain.TokenSecrets;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

@Service
public class ExchangeTokenUseCase {
    private final GrantRepository grantRepository;
    private final TokenIssuer tokenIssuer;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public ExchangeTokenUseCase(
        GrantRepository grantRepository,
        TokenIssuer tokenIssuer,
        PasswordEncoder passwordEncoder,
        Clock clock
    ) {
        this.grantRepository = grantRepository;
        this.tokenIssuer = tokenIssuer;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    public sealed interface Request permits AuthorizationCode, Refresh, ClientCredentials {}

    public record AuthorizationCode(UUID clientId, String code, String redirectUri, String verifier)
            implements Request {}

    public record Refresh(UUID clientId, String refreshToken) implements Request {}

    public record ClientCredentials(UUID clientId, String secret, String audience)
            implements Request {}

    public record Result(TokenIssuer.Access access, String refreshToken) {}

    public static final class ReusedRefreshToken extends RuntimeException {}

    @Transactional(noRollbackFor = ReusedRefreshToken.class)
    public Result execute(Request request) {
        return switch (request) {
            case AuthorizationCode code -> exchange(code);
            case Refresh refresh -> rotate(refresh);
            case ClientCredentials credentials -> authenticate(credentials);
        };
    }

    private Result exchange(AuthorizationCode request) {
        var code =
                grantRepository
                        .consumeCode(TokenSecrets.digest(request.code()))
                        .orElseThrow(OAuthFailure::invalidGrant);
        if (!code.client().equals(request.clientId())
                || !code.redirectUri().equals(request.redirectUri())) {
            throw OAuthFailure.invalidGrant();
        }
        TokenSecrets.verify(
            request.verifier(),
            code.challenge()
        );
        UUID session = UUID.randomUUID();
        grantRepository.createSession(
            session,
            code.subject(),
            code.client(),
            code.audience(),
            clock.instant().plus(Duration.ofDays(7))
        );
        return issueRefresh(
            session,
            code.subject(),
            code.client(),
            code.audience()
        );
    }

    private Result rotate(Refresh request) {
        String digest = TokenSecrets.digest(request.refreshToken());
        var session = grantRepository.lockRefresh(digest).orElseThrow(OAuthFailure::invalidGrant);
        if (!session.client().equals(request.clientId()) || session.revoked())
            throw OAuthFailure.invalidGrant();
        if (session.consumed()) {
            grantRepository.revokeSession(session.id());
            throw new ReusedRefreshToken();
        }
        grantRepository.consumeRefresh(digest);
        return issueRefresh(
            session.id(),
            session.subject(),
            session.client(),
            session.audience()
        );
    }

    private Result issueRefresh(
        UUID session,
        UUID subject,
        UUID client,
        String audience
    ) {
        String refreshToken = TokenSecrets.generate();
        grantRepository.addRefresh(
            session,
            TokenSecrets.digest(refreshToken)
        );
        return new Result(
            tokenIssuer.issue(
                subject,
                client,
                audience
            ),
            refreshToken
        );
    }

    private Result authenticate(ClientCredentials request) {
        var failure = new OAuthFailure("invalid_client");
        var client = grantRepository.findClient(request.clientId()).orElseThrow(() -> failure);
        if (client.subject() == null
                || !grantRepository.activeSecrets(client.id()).stream()
                        .anyMatch(hash -> passwordEncoder.matches(
                            request.secret(),
                            hash
                        )))
            throw failure;
        if (!client.audience().equals(request.audience())) throw new OAuthFailure("invalid_target");
        return new Result(
            tokenIssuer.issue(
                client.subject(),
                client.id(),
                client.audience()
            ),
            null
        );
    }
}
