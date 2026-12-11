package com.diploma.storagepolicy.application.usecase.revision;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.revision.DemandEstimate;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyInput;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CalculateRevisionPolicyUseCaseTest {
    private static final UUID SOURCE = UUID.fromString("aeb338ec-8004-4fc8-9a89-768baba4fd17");
    private static final List<CompressionProfile> NONE = List.of(new CompressionProfile(
        "NONE",
        1,
        0,
        0,
        0,
        0
    ));
    private static final List<RevisionPolicyInput.Copy> IN_C = List.of(
            new RevisionPolicyInput.Copy(
                "C",
                SOURCE,
                "NONE",
                1_000_000_000L
            )
    );
    private static final List<RevisionPolicyInput.Region> REGIONS = List.of(
        region(
            "A",
            2
        ),
        region(
            "B",
            1
        ),
        region(
            "C",
            1
        )
    );
    private static final List<NetworkLink> LINKS = List.of(
        new NetworkLink(
            "C",
            "A",
            100,
            5
        ),
        new NetworkLink(
            "C",
            "B",
            100,
            1
        ),
        new NetworkLink(
            "B",
            "A",
            100,
            5
        ),
        new NetworkLink(
            "A",
            "B",
            100,
            5
        )
    );

    private final CalculateRevisionPolicyUseCase calculateRevisionPolicyUseCase = new CalculateRevisionPolicyUseCase();

    @Test
    void firstEvaluationCreatesWholeMandatorySetDespiteHigherCost() {
        var result = calculate(
            3,
            IN_C,
            LINKS,
            List.of(),
            null,
            null
        );
        assertThat(result.targets()).containsExactly(
            new RevisionPolicyResult.Target(
                "A",
                "NONE",
                SOURCE
            ),
            new RevisionPolicyResult.Target(
                "B",
                "NONE",
                SOURCE
            ),
            new RevisionPolicyResult.Target(
                "C",
                "NONE",
                null
            )
        );
        assertThat(result.remainingDeficit()).isZero();
    }

    @Test
    void unknownDemandSelectsCheaperReachableCopyWithoutInventingReads() {
        var result = calculate(
            2,
            IN_C,
            LINKS,
            List.of(),
            null,
            null
        );
        assertThat(result.demandSource()).isEqualTo(DemandEstimate.Source.UNKNOWN);
        assertThat(regions(result)).containsExactly(
            "B",
            "C"
        );
        assertThat(regions(calculate(
            1,
            IN_C,
            LINKS,
            List.of(),
            null,
            null
        ))).containsExactly("C");
    }

    @Test
    void classHistoryCountsExposureIncludingZeroAndPrecedesConfiguredDemand() {
        var history = List.of(
            new RevisionPolicyInput.History(
                "A",
                0,
                4
            ),
            new RevisionPolicyInput.History(
                "A",
                400,
                4
            ),
            new RevisionPolicyInput.History(
                "B",
                0,
                8
            ),
            new RevisionPolicyInput.History(
                "C",
                0,
                8
            )
        );
        var data = input(
            2,
            IN_C,
            LINKS,
            history,
            Map.of(
                "B",
                60d
            ),
            null
        );
        assertThat(DemandEstimate.from(data).readsPerHour()).containsEntry(
            "A",
            50d
        );
        var result = calculateRevisionPolicyUseCase.execute(data);
        assertThat(result.demandSource()).isEqualTo(DemandEstimate.Source.CLASS_HISTORY);
        assertThat(regions(result)).containsExactly(
            "A",
            "C"
        );
    }

    @Test
    void insufficientHistoryFallsBackToConfiguredAndObservedZeroIsKnown() {
        var history = List.of(new RevisionPolicyInput.History(
            "A",
            5,
            1
        ));
        var configured = calculate(
            2,
            IN_C,
            LINKS,
            history,
            Map.of(
                "A",
                50d
            ),
            null
        );
        assertThat(configured.demandSource()).isEqualTo(DemandEstimate.Source.CONFIGURED);
        assertThat(regions(configured)).containsExactly(
            "A",
            "C"
        );
        var observed = calculate(
            2,
            IN_C,
            LINKS,
            history,
            Map.of(
                "A",
                50d
            ),
            Map.of(
                "A",
                0d
            )
        );
        assertThat(observed.demandSource()).isEqualTo(DemandEstimate.Source.OBSERVED);
        assertThat(regions(observed)).containsExactly(
            "B",
            "C"
        );
    }

    @Test
    void rejectsMissingPathsAndUnreachableCandidatesWithoutRemovingLastSource() {
        var result = calculate(
            3,
            IN_C,
            List.of(LINKS.getFirst()),
            List.of(),
            null,
            null
        );
        assertThat(regions(result)).containsExactly(
            "A",
            "C"
        );
        assertThat(result.remainingDeficit()).isOne();
        assertThat(result.reason()).isEqualTo("INSUFFICIENT_ELIGIBLE_REGIONS");
        var noSource = calculate(
            2,
            List.of(),
            LINKS,
            List.of(),
            null,
            null
        );
        assertThat(noSource.targets()).isEmpty();
        assertThat(noSource.remainingDeficit()).isEqualTo(2);
        assertThat(noSource.cost()).isNull();
    }

    @Test
    void recordsUnavailableReadPricesWithoutTreatingMissingEdgeAsFree() {
        var result = calculate(
            1,
            IN_C,
            List.of(),
            List.of(),
            Map.of(
                "A",
                1d
            ),
            null
        );
        assertThat(result.cost()).isNull();
        assertThat(regions(result)).containsExactly("C");
    }

    @Test
    void mixedProfilesUseActualEncodedBytesForCapacityAndSelectConcreteSource() {
        var gzip = new CompressionProfile(
            "GZIP",
            2,
            0.1,
            0.1,
            1,
            1
        );
        var gzipCopy = new RevisionPolicyInput.Copy(
            "B",
            UUID.randomUUID(),
            "GZIP",
            71
        );
        var noneCopy = new RevisionPolicyInput.Copy(
            "C",
            SOURCE,
            "NONE",
            200
        );
        var limited = new RevisionPolicyInput.Region(
            "A",
            true,
            true,
            71,
            1,
            0.99,
            1
        );
        var data = new RevisionPolicyInput(
            200,
            3,
            3,
            List.of(
                limited,
                REGIONS.get(1),
                REGIONS.get(2)
            ),
            List.of(
                noneCopy,
                gzipCopy
            ),
            LINKS,
            List.of(),
            null,
            null,
            1,
            List.of(
                NONE.getFirst(),
                gzip
            ),
            null,
            100,
            0.99
        );
        var result = calculateRevisionPolicyUseCase.execute(data);
        assertThat(result.remainingDeficit()).isZero();
        assertThat(result.targets()).contains(new RevisionPolicyResult.Target(
            "A",
            "GZIP",
            gzipCopy.representationId()
        ));
        assertThat(result.targets()).contains(new RevisionPolicyResult.Target(
            "B",
            "GZIP",
            null
        ));
    }

    @Test
    void duplicateRegionsAndNonFinitePricesAreRejectedAtInput() {
        var copy = IN_C.getFirst();
        assertThatThrownBy(() -> calculate(
            2,
            List.of(
                copy,
                copy
            ),
            LINKS,
            List.of(),
            null,
            null
        ))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> region(
            "D",
            Double.NaN
        )).isInstanceOf(IllegalArgumentException.class);
    }

    private static List<String> regions(RevisionPolicyResult result) {
        return result.targets().stream().map(RevisionPolicyResult.Target::region).toList();
    }

    @Test
    void reportsUnrecoverableMinimumWhenTheLastVerifiedSourceIsGone() {
        var result=calculate(2,List.of(),List.of(),List.of(),null,null);
        assertThat(result.targets()).isEmpty();
        assertThat(result.remainingDeficit()).isEqualTo(2);
        assertThat(result.reason()).isEqualTo("NO_READY_SOURCE");
    }

    private RevisionPolicyResult calculate(
        int min,
        List<RevisionPolicyInput.Copy> copies,
        List<NetworkLink> links,
        List<RevisionPolicyInput.History> history,
        Map<String, Double> configured,
        Map<String, Double> observed
    ) {
        return calculateRevisionPolicyUseCase.execute(input(
            min,
            copies,
            links,
            history,
            configured,
            observed
        ));
    }

    private static RevisionPolicyInput input(
        int min,
        List<RevisionPolicyInput.Copy> copies,
        List<NetworkLink> links,
        List<RevisionPolicyInput.History> history,
        Map<String, Double> configured,
        Map<String, Double> observed
    ) {
        return new RevisionPolicyInput(
            1_000_000_000L,
            min,
            Math.max(
                2,
                min
            ),
            REGIONS,
            copies,
            links,
            history,
            configured,
            observed,
            3,
            NONE,
            null,
            25,
            0.95
        );
    }

    private static RevisionPolicyInput.Region region(
        String code,
        double storageCost
    ) {
        return new RevisionPolicyInput.Region(
            code,
            true,
            true,
            10_000_000_000L,
            storageCost,
            0.99,
            1
        );
    }
}
