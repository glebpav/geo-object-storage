package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.PolicySettings;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Repository
class JdbcPolicySettings implements PolicySettings {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EvaluationSignals evaluationSignals;

    JdbcPolicySettings(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper,
        EvaluationSignals evaluationSignals
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.evaluationSignals = evaluationSignals;
    }

    @Override
    public void requireAdministrator(UUID actor) {
        if (!jdbcClient
                .sql(
                        "SELECT EXISTS(SELECT FROM system_grant WHERE subject_id=? AND"
                                + " permission_key='MANAGE_POLICY')")
                .param(actor)
                .query(Boolean.class)
                .single()) {
            throw new AccessDeniedException("Policy administration required");
        }
    }

    @Override
    public Configuration read(Section section) {
        String column = section == Section.MODEL ? "model" : "settings";
        return jdbcClient.sql("SELECT version," + column + " FROM scheduler_config ORDER BY version DESC LIMIT 1")
                .query((row, index) -> new Configuration(
                    row.getLong(1),
                    objectMapper.readTree(row.getString(2))
                )).single();
    }

    @Override
    public Configuration replace(
        UUID actor,
        Section section,
        Change change
    ) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(76001132)").query((rs, n) -> true).single();
        var prior = read(Section.SCHEDULER);
        if (prior.version() != change.expectedVersion())
            throw new Conflict();
        long next = Math.addExact(
            prior.version(),
            1
        );
        jdbcClient
                .sql(
                        "INSERT INTO scheduler_config(version,settings,model,author_id) VALUES"
                                + " (?,?::jsonb,?::jsonb,?)")
                .params(
                    next,
                    (section == Section.MODEL ? prior.settings() : change.settings()).toString(),
                    (section == Section.MODEL ? change.settings() : read(Section.MODEL).settings()).toString(),
                    actor
                )
                .update();
        evaluationSignals.environmentChanged(EvaluationSignals.id("CONFIG/" + next));
        return new Configuration(
            next,
            change.settings()
        );
    }
}
