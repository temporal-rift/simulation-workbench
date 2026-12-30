package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class FactionForecastTest {
    @Test
    void hybridPreservesAnticipationOutsideThread() {
        var before = PinnedDecisions.corpus();
        var views = PinnedDecisions.corpus();
        for (var view : views) {
            if (view.faction() == Faction.WEAVERS
                    && view.window() instanceof DecisionWindow.ActionRound round
                    && round.specials().stream()
                            .anyMatch(s -> s.action() == SpecialAction.THREAD && !s.unavailable())) {
                continue;
            }
            var sample =
                    PolicyEntropy.derive(47, view.seatIndex(), view.window().ref(), 0);
            var control =
                    PolicyEntropy.derive(47, view.seatIndex(), view.window().ref(), 0);
            assertThat(BaselinePolicies.UTILITY_THREAD.policy().decide(view, Set.of(), sample))
                    .isEqualTo(BaselinePolicies.ANTICIPATION.policy().decide(view, Set.of(), control));
            assertThat(sample.nextIndex(Integer.MAX_VALUE)).isEqualTo(control.nextIndex(Integer.MAX_VALUE));
        }
        assertThat(views).isEqualTo(before);
    }

    @Test
    void threadUsesUtilityWhilePreservingForecastEntropyAndRetryExclusions() {
        var view = observation(Faction.WEAVERS);
        var before = observation(Faction.WEAVERS);
        Set<Candidate> excluded = Set.of();
        for (int retry = 0; retry < 2; retry++) {
            var sample = PolicyEntropy.derive(5, 0, view.window().ref(), retry);
            var control = PolicyEntropy.derive(5, 0, view.window().ref(), retry);
            var hybrid = BaselinePolicies.UTILITY_THREAD.policy().decide(view, excluded, sample);
            var original = BaselinePolicies.ANTICIPATION.policy().decide(view, excluded, control);
            var expected = BaselinePolicies.FACTION_UTILITY
                    .policy()
                    .decide(
                            view,
                            excluded,
                            PolicyEntropy.derive(5, 0, view.window().ref(), retry));
            assertThat(hybrid).isEqualTo(expected);
            assertThat(sample.nextIndex(Integer.MAX_VALUE)).isEqualTo(control.nextIndex(Integer.MAX_VALUE));
            if (retry == 0) {
                assertThat(hybrid).isNotEqualTo(original);
                excluded = Set.of(((PolicyDecision.Chosen) hybrid).candidate());
            }
        }
        assertThat(view).isEqualTo(before);
    }

    private static EntitledObservation observation(Faction faction) {
        boolean declaring = faction == Faction.ACTIVISTS;
        DecisionWindow window = declaring
                ? new DecisionWindow.Declaration(2, List.of(DeclarationMode.MOMENTUM))
                : new DecisionWindow.ActionRound(
                        2,
                        2,
                        List.of(),
                        List.of(),
                        List.of(PolicyFixtures.specialsOf(faction).getFirst()));
        var rival = PolicyFixtures.players().getFirst();
        var support = new Board.PublicDeclaration(
                rival,
                DeclarationMode.RALLY,
                PolicyFixtures.EVENT_A,
                declaring ? PolicyFixtures.A_LOW : PolicyFixtures.id(0xA2));
        var board = new Board(List.of(support), null, List.of(), null, List.of());
        return new EntitledObservation(0, faction, List.of(event(0xA0), event(0xB0)), List.of(rival), window, board);
    }

    private static EventView event(int base) {
        return new EventView(
                PolicyFixtures.id(base),
                List.of(
                        new OutcomeView(PolicyFixtures.id(base + 1), 26, null),
                        new OutcomeView(PolicyFixtures.id(base + 2), 32, null),
                        new OutcomeView(PolicyFixtures.id(base + 3), 42, null)));
    }

    @ParameterizedTest
    @EnumSource(
            value = Faction.class,
            names = {"ERASERS", "WEAVERS", "PROPHETS", "ACTIVISTS"})
    void avoidsPressureWithoutChangingTheObservation(Faction faction) {
        var view = observation(faction);
        var before = observation(faction);
        var policy = BaselinePolicies.ANTICIPATION.policy();
        var entropy = PolicyEntropy.derive(5, 0, view.window().ref(), 0);
        var result = policy.decide(view, Set.of(), entropy);
        Candidate expected = faction == Faction.ACTIVISTS
                ? new Candidate.Declare(DeclarationMode.MOMENTUM, PolicyFixtures.EVENT_B, PolicyFixtures.id(0xB1))
                : new Candidate.RoundPlan(
                        null,
                        new Candidate.PlaySpecial(
                                PolicyFixtures.specialsOf(faction).getFirst().action(),
                                new Target.EventOutcome(PolicyFixtures.EVENT_B, PolicyFixtures.id(0xB3))));
        assertThat(result).isEqualTo(new PolicyDecision.Chosen(expected));
        assertThat(policy.decide(
                        view,
                        Set.of(expected),
                        PolicyEntropy.derive(5, 0, view.window().ref(), 0)))
                .isNotEqualTo(result);
        assertThat(view).usingRecursiveComparison().isEqualTo(before);
    }

    @ParameterizedTest
    @EnumSource(
            value = Faction.class,
            names = {"ERASERS", "WEAVERS", "PROPHETS", "ACTIVISTS"})
    void completeDecisionConsumesExactlyOneForecast(Faction faction) {
        var view = observation(faction);
        var expected = PolicyEntropy.derive(5, view.seatIndex(), view.window().ref(), 0);
        var actual = PolicyEntropy.derive(5, view.seatIndex(), view.window().ref(), 0);
        var sample = new FactionForecast(view, expected);
        assertThat(sample.confidence(PolicyFixtures.id(0xB3))).isPositive();

        var result = BaselinePolicies.ANTICIPATION.policy().decide(view, Set.of(), actual);

        assertThat(result).isInstanceOf(PolicyDecision.Chosen.class);
        for (int i = 0; i < 8; i++) {
            assertThat(actual.nextIndex(Integer.MAX_VALUE)).isEqualTo(expected.nextIndex(Integer.MAX_VALUE));
        }
    }

    @Test
    void additionalTargetsReuseTheSameSample() {
        var view = observation(Faction.ERASERS);
        var entropy = spy(PolicyEntropy.derive(5, 0, view.window().ref(), 0));
        var forecast = new FactionForecast(view, entropy);
        clearInvocations(entropy);
        assertThat(forecast.confidence(PolicyFixtures.A_HIGH)).isLessThan(forecast.confidence(PolicyFixtures.id(0xB3)));
        verifyNoInteractions(entropy);
    }
}
