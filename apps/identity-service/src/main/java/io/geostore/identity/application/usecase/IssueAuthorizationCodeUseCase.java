package io.geostore.identity.application.usecase;

import io.geostore.identity.application.boundary.GrantRepository;
import io.geostore.identity.domain.OAuthFailure;
import io.geostore.identity.domain.TokenSecrets;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.UUID;

@Service
public class IssueAuthorizationCodeUseCase {
    private final GrantRepository grantRepository;
    private final Clock clock;

    public IssueAuthorizationCodeUseCase(
        GrantRepository grantRepository,
        Clock clock
    ) {
        this.grantRepository = grantRepository;
        this.clock = clock;
    }

    public record Command(
            String login,
            UUID clientId,
            String redirectUri,
            String challenge,
            String audience
    ) {}

    @Transactional
    public String execute(Command command) {
        var client = grantRepository.findClient(command.clientId()).orElseThrow(OAuthFailure::invalidRequest);
        if (client.redirectUri() == null || !client.redirectUri().equals(command.redirectUri())) {
            throw OAuthFailure.invalidRequest();
        }
        boolean sameAudience = client.audience().equals(command.audience());
        if (!sameAudience) throw OAuthFailure.invalidRequest();
        TokenSecrets.requireChallenge(command.challenge());
        UUID subject = grantRepository.findUser(command.login()).orElseThrow(OAuthFailure::invalidGrant);
        String value = TokenSecrets.generate();
        grantRepository.saveCode(
            TokenSecrets.digest(value),
            new GrantRepository.Code(
                subject,
                client.id(),
                command.audience(),
                client.redirectUri(),
                command.challenge()
            ),
            clock.instant().plusSeconds(90)
        );
        return value;
    }
}
