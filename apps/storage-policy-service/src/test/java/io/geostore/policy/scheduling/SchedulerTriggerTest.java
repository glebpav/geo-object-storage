package io.geostore.policy.scheduling;

import static io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase.Reason.*;

import static org.assertj.core.api.Assertions.assertThat;

import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase;
import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase.*;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

class SchedulerTriggerTest {
    private final AssessEvaluationTriggerUseCase assess = new AssessEvaluationTriggerUseCase();
    private final Instant end = Instant.parse("2026-12-10T16:00:00Z");

    @Test
    void mandatoryAndManualReasonsSurviveAllFlagsAndCooldown() {
        var result =
                assess.execute(
                    settings(Set.of()),
                    new Signal(
                        end,
                        Set.of(
                            MISSING_REPLICA,
                            MANUAL,
                            CONSTRAINT_VIOLATION
                        ),
                        end.minusSeconds(1),
                        null,
                        null,
                        0,
                        0,
                        0,
                        false,
                        null,
                        null
                    )
                );
        assertThat(result.reasons())
                .containsExactlyInAnyOrder(
                    MISSING_REPLICA,
                    MANUAL,
                    CONSTRAINT_VIOLATION
                );
    }

    @Test
    void combinesStableGeographyAndDueTimerWithoutAnIntensityChange() {
        var flags = settings(Set.of(
            INTENSITY,
            GEOGRAPHY,
            PERIODIC
        ));
        var first =
                assess.execute(
                    flags,
                    new Signal(
                        end,
                        Set.of(),
                        end.minusSeconds(20000),
                        Map.of(
                            "A",
                            90d,
                            "B",
                            10d
                        ),
                        Map.of(
                            "A",
                            25d,
                            "B",
                            75d
                        ),
                        0,
                        1,
                        0,
                        false,
                        end.minusSeconds(3600),
                        new Window(
                            end.minusSeconds(3600),
                            true,
                            Map.of(
                                "A",
                                10L,
                                "B",
                                90L
                            )
                        )
                    )
                );
        assertThat(first.reasons()).containsExactlyInAnyOrder(
            GEOGRAPHY,
            PERIODIC
        );
        assertThat(first.rates()).containsEntry(
            "A",
            17.5d
        ).containsEntry(
            "B",
            82.5d
        );
    }

    @Test
    void incompleteOrMissingWindowBreaksPersistenceAndCannotProveIdleness() {
        var idle = settings(Set.of(IDLE));
        var unknown =
                assess.execute(
                    idle,
                    new Signal(
                        end,
                        Set.of(),
                        null,
                        Map.of(),
                        Map.of(),
                        1,
                        1,
                        3600,
                        false,
                        end.minusSeconds(3600),
                        new Window(
                            end.minusSeconds(3600),
                            false,
                            Map.of()
                        )
                    )
                );
        assertThat(unknown.quietSeconds()).isZero();
        assertThat(unknown.rates()).isNull();
        assertThat(unknown.reasons()).isEmpty();
        var gap =
                assess.execute(
                    idle,
                    new Signal(
                        end,
                        Set.of(),
                        null,
                        Map.of(),
                        Map.of(),
                        1,
                        1,
                        3600,
                        false,
                        end.minusSeconds(7200),
                        new Window(
                            end.minusSeconds(3600),
                            true,
                            Map.of()
                        )
                    )
                );
        assertThat(gap.quietSeconds()).isEqualTo(3600);
        assertThat(gap.reasons()).isEmpty();
        var quiet =
                assess.execute(
                    idle,
                    new Signal(
                        end.plusSeconds(3600),
                        Set.of(),
                        null,
                        Map.of(),
                        Map.of(),
                        0,
                        0,
                        gap.quietSeconds(),
                        false,
                        end,
                        new Window(
                            end,
                            true,
                            Map.of()
                        )
                    )
                );
        assertThat(quiet.reasons()).containsExactly(IDLE);
        var repeat =
                assess.execute(
                    idle,
                    new Signal(
                        end.plusSeconds(7200),
                        Set.of(),
                        null,
                        Map.of(),
                        Map.of(),
                        0,
                        0,
                        quiet.quietSeconds(),
                        quiet.notifiedIdle(),
                        end.plusSeconds(3600),
                        new Window(
                            end.plusSeconds(3600),
                            true,
                            Map.of()
                        )
                    )
                );
        assertThat(repeat.reasons()).isEmpty();
    }

    @Test
    void growthFromZeroUsesAbsoluteThresholdAndRequiresConsecutiveClosedWindows() {
        var parameters = settings(Set.of(INTENSITY));
        var result =
                assess.execute(
                    parameters,
                    new Signal(
                        end,
                        Set.of(),
                        null,
                        Map.of(),
                        Map.of(
                            "A",
                            20d
                        ),
                        1,
                        0,
                        0,
                        false,
                        end.minusSeconds(3600),
                        new Window(
                            end.minusSeconds(3600),
                            true,
                            Map.of(
                                "A",
                                20L
                            )
                        )
                    )
                );
        assertThat(result.reasons()).containsExactly(INTENSITY);
        var duplicate =
                assess.execute(
                    parameters,
                    new Signal(
                        end,
                        Set.of(),
                        null,
                        Map.of(),
                        result.rates(),
                        2,
                        0,
                        0,
                        false,
                        end,
                        new Window(
                            end.minusSeconds(3600),
                            true,
                            Map.of(
                                "A",
                                20L
                            )
                        )
                    )
                );
        assertThat(duplicate.reasons()).isEmpty();
    }

    private Settings settings(Set<Reason> flags) {
        return new Settings(
            flags,
            3600,
            .5,
            10,
            .3,
            .2,
            10,
            2,
            7200,
            30,
            7200,
            50,
            3
        );
    }
}
