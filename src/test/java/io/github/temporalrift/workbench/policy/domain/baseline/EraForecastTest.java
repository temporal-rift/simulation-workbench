package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class EraForecastTest {
    @Test
    void strictLeadNeedsEveryReferenceAndActualSourceWeight() {
        var tie = new TransferSequence(3, new int[] {40, 40, 4, 10}, new int[] {0, 1});
        assertThat(tie.move(30, 0).leads()).isFalse();
        assertThat(tie.move(45, 2).leads()).isFalse();
        assertThat(tie.move(30, 0).move(1, -1).leads()).isTrue();
        assertThat(tie.leads()).isFalse();
        assertThat(new TransferSequence(1, new int[] {90, 80}, new int[] {0})
                        .move(30, -1)
                        .leads())
                .isFalse();
    }

    @Test
    void futureSwingCanDrawFromANonleaderButNeverFromTheTargetOrARemovedOutcome() {
        var cards = List.of(PolicyFixtures.card(2, CardType.SWING));
        var reachable = new TransferSequence(2, new int[] {0, 90, 0}, new int[] {0});
        assertThat(reachable.reachable(cards, null, 1)).isTrue();
        var depleted = new TransferSequence(2, new int[] {0, -1, 0}, new int[] {0});
        assertThat(depleted.reachable(cards, null, 1)).isFalse();
    }

    @Test
    void distinctRemainingTransfersFitOnlyInRemainingSlots() {
        var push = PolicyFixtures.card(1, CardType.PUSH);
        var swing = PolicyFixtures.card(2, CardType.SWING);
        var cards = List.of(push, swing);
        var state = new TransferSequence(1, new int[] {75, 5}, new int[] {0});
        assertThat(state.reachable(cards, null, 2)).isTrue();
        assertThat(state.reachable(cards, null, 1)).isFalse();
        assertThat(state.reachable(cards, push.cardInstanceId(), 2)).isFalse();
        assertThat(state.reachable(cards, swing.cardInstanceId(), 2)).isFalse();
    }

    @Test
    void alternativesShareOneSampleAndDoNotChangeObservations() {
        var view = PolicyFixtures.actionRound(Faction.REVISIONISTS);
        var round = (ActionRound) view.window();
        var expected = PolicyEntropy.derive(47, 0, round.ref(), 0);
        var actual = PolicyEntropy.derive(47, 0, round.ref(), 0);
        var forecast = new EraForecast(view, round, actual);
        var reference = new EraForecast(view, round, expected);
        for (var event : view.events()) {
            for (var outcome : event.outcomes()) {
                var target = new Target.EventOutcome(event.eventId(), outcome.outcomeId());
                var rewrite = new Candidate.PlaySpecial(SpecialAction.REWRITE, target);
                var push = new Candidate.PlayCard(
                        PolicyFixtures.card(1, CardType.PUSH).cardInstanceId(), target);
                assertThat(forecast.bonus(push, rewrite)).isEqualTo(reference.bonus(push, rewrite));
                forecast.bonus(null, rewrite);
            }
        }
        assertThat(actual.nextIndex(Integer.MAX_VALUE)).isEqualTo(expected.nextIndex(Integer.MAX_VALUE));
        assertThat(view).isEqualTo(PolicyFixtures.actionRound(Faction.REVISIONISTS));
    }

    @Test
    void experimentalAssignmentsRespectRetriesAndDelegateOtherFactions() {
        var policy = BaselinePolicies.find("revisionist-rounds").orElseThrow().policy();
        for (var faction : Faction.values()) {
            var view = PolicyFixtures.actionRound(faction);
            var choice = policy.decide(
                    view, Set.of(), PolicyEntropy.derive(47, 0, view.window().ref(), 0));
            var selected = ((PolicyDecision.Chosen) choice).candidate();
            assertThat(policy.decide(
                            view,
                            Set.of(selected),
                            PolicyEntropy.derive(47, 0, view.window().ref(), 1)))
                    .isNotEqualTo(choice);
            if (faction != Faction.REVISIONISTS) {
                assertThat(choice)
                        .isEqualTo(BaselinePolicies.MONTE_CARLO
                                .policy()
                                .decide(
                                        view,
                                        Set.of(),
                                        PolicyEntropy.derive(
                                                47, 0, view.window().ref(), 0)));
            }
        }
    }
}
