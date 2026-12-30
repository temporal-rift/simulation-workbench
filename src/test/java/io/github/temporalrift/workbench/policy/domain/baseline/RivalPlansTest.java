package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.shared.game.Faction;

class RivalPlansTest {
    @Test
    void publicCommitmentsConstrainTheSampleAndHiddenRolesRemainDistinct() {
        var rival = PolicyFixtures.players().getFirst();
        var declaration =
                new Board.PublicDeclaration(rival, DeclarationMode.RALLY, PolicyFixtures.EVENT_A, PolicyFixtures.A_LOW);
        var link = new Board.PendingLink(PolicyFixtures.EVENT_A, PolicyFixtures.A_HIGH);
        var chain = new Board.ChainView(Board.ChainStatus.ACTIVE, 0, link, List.of());
        var board = new Board(List.of(declaration), null, List.of(), chain, List.of());
        var view = PolicyFixtures.actionRound(Faction.ERASERS).withBoard(board);
        var samples = hypotheses(view);
        var entropy = PolicyEntropy.derive(8, 0, view.window().ref(), 0);
        for (int i = 0; i < RivalPressure.TRIALS; i++) {
            var plans = samples.sample(entropy);
            assertThat(plans)
                    .extracting(RivalPlans.Plan::role)
                    .contains(Faction.ACTIVISTS, Faction.WEAVERS)
                    .doesNotContain(Faction.ERASERS)
                    .doesNotHaveDuplicates();
            assertThat(plans).extracting(RivalPlans.Plan::goal).contains(PolicyFixtures.A_LOW, PolicyFixtures.A_HIGH);
        }
    }

    private static RivalPlans hypotheses(EntitledObservation view) {
        return new RivalPlans(
                view,
                view.events().stream()
                        .flatMap(event -> event.outcomes().stream())
                        .toList());
    }

    @Test
    void aReversalTransfersFromAnOpeningLeaderInTheSameEvent() {
        var base = PolicyFixtures.actionRound(Faction.PROPHETS);
        var view = new EntitledObservation(
                0,
                base.faction(),
                base.events(),
                List.of(PolicyFixtures.id(1), PolicyFixtures.id(2), PolicyFixtures.id(3), PolicyFixtures.id(4)),
                base.window());
        var plans =
                hypotheses(view).sample(PolicyEntropy.derive(9, 0, view.window().ref(), 0));
        var reversal = plans.stream()
                .filter(p -> p.role() == Faction.REVISIONISTS)
                .findFirst()
                .orElseThrow();
        assertThat(view.events())
                .anyMatch(event -> event.outcomes().getLast().outcomeId().equals(reversal.source())
                        && event.outcomes().get(1).outcomeId().equals(reversal.goal()));
    }

    @Test
    void aProphetPredictionDoesNotPreventAnEraserFromRemovingIt() {
        var base = PolicyFixtures.actionRound(Faction.REVISIONISTS);
        var view = new EntitledObservation(
                0,
                base.faction(),
                List.of(base.events().getFirst()),
                List.of(PolicyFixtures.id(1), PolicyFixtures.id(2), PolicyFixtures.id(3), PolicyFixtures.id(4)),
                base.window());
        var pressure = new RivalPressure(
                view, 1, 2, PolicyEntropy.derive(9, 0, view.window().ref(), 0));
        for (int trial = 0; trial < RivalPressure.TRIALS; trial++) {
            assertThat(pressure.removed(PolicyFixtures.A_HIGH, trial)).isTrue();
            assertThat(pressure.removed(PolicyFixtures.A_LOW, trial)).isFalse();
        }
    }

    @Test
    void calibratedChoicesRespectProbabilityBoundaries() {
        for (int round = 1; round <= 3; round++) {
            for (boolean previous : List.of(true, false)) {
                var rates = RivalRates.forRound(round, previous);
                assertThat(rates.support()).isBetween(1, 99);
                assertThat(rates.support() + rates.suppress()).isLessThanOrEqualTo(100);
                assertThat(rates.shifter(rates.support())).isTrue();
                assertThat(rates.shifter(rates.support() + rates.suppress())).isFalse();
            }
        }
    }
}
