package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.CardCategory;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.HandSelection;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.HandCard;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableCard;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.TargetShape;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;
import io.github.temporalrift.workbench.shared.window.WindowKind;

class ReversalForecastTest {
    private static final UUID RIVAL = PolicyFixtures.players().getFirst();
    private static final UUID TARGET = PolicyFixtures.A_LOW;
    private static final UUID EVENT = PolicyFixtures.EVENT_A;
    private static final UUID LEADER = PolicyFixtures.A_HIGH;
    private static final UUID SECOND = PolicyFixtures.id(0xA2);
    private static final PlayableCard PUSH =
            new PlayableCard(PolicyFixtures.card(1, CardType.PUSH), TargetShape.EVENT_OUTCOME, 1);
    private static final ActionRound LAST =
            new ActionRound(1, 3, List.of(new HandCard(PUSH.card(), true)), List.of(PUSH), List.of());

    private static PolicyEntropy seed(long seed) {
        return PolicyEntropy.derive(seed, 0, LAST.ref(), 0);
    }

    private static EntitledObservation observation(Board board) {
        return new EntitledObservation(0, Faction.REVISIONISTS, PolicyFixtures.events(), List.of(RIVAL), LAST, board);
    }

    private static EntitledObservation withSignals(Board.RoundSummary summary) {
        var declaration = new Board.PublicDeclaration(RIVAL, DeclarationMode.RALLY, EVENT, TARGET);
        return observation(new Board(List.of(declaration), summary, List.of(), null, List.of()));
    }

    @Test
    void keepsBothTransferTypesAcrossDifferentOpeningDeficitsAndRetries() {
        var deal = List.of(
                PolicyFixtures.card(1, CardType.PUSH),
                PolicyFixtures.card(2, CardType.SWING),
                PolicyFixtures.card(3, CardType.REDIRECT),
                PolicyFixtures.card(4, CardType.DETONATE),
                PolicyFixtures.card(5, CardType.STABILIZE),
                PolicyFixtures.card(6, CardType.SCAN),
                PolicyFixtures.card(7, CardType.TRACE));
        var hand = new HandSelection(1, deal, 5);
        var policy = BaselinePolicies.MONTE_CARLO.policy();
        for (int opening : List.of(51, 70)) {
            var event = new EventView(
                    EVENT,
                    List.of(new OutcomeView(LEADER, opening, null), new OutcomeView(TARGET, 100 - opening, null)));
            var view = new EntitledObservation(0, Faction.REVISIONISTS, List.of(event), List.of(RIVAL), hand);
            var first = policy.decide(view, Set.of(), PolicyEntropy.derive(47, 0, hand.ref(), 0));
            var kept = (Candidate.KeepHand) ((PolicyDecision.Chosen) first).candidate();
            assertThat(kept.cardInstanceIds())
                    .containsExactlyInAnyOrderElementsOf(deal.stream()
                            .limit(5)
                            .map(DealtCard::cardInstanceId)
                            .toList());
            var retry = policy.decide(view, Set.of(kept), PolicyEntropy.derive(47, 0, hand.ref(), 1));
            var alternative = (Candidate.KeepHand) ((PolicyDecision.Chosen) retry).candidate();
            assertThat(alternative).isNotEqualTo(kept);
            assertThat(alternative.cardInstanceIds())
                    .hasSize(5)
                    .contains(deal.getFirst().cardInstanceId(), deal.get(1).cardInstanceId());
        }
    }

    @Test
    void lastRoundCanMimicOnlyAnExistingCommitmentWhenAvailable() {
        var target = new Target.EventOutcome(EVENT, TARGET);
        var mimic = new PlayableSpecial(SpecialAction.MIMIC, TargetShape.EVENT_OUTCOME);
        var blocked = new PlayableSpecial(SpecialAction.MIMIC, TargetShape.EVENT_OUTCOME, "EXHAUSTED");
        var locked = new Board.OwnSubmission(
                WindowKind.ACTION_ROUND,
                1,
                null,
                null,
                SpecialAction.REWRITE,
                EVENT,
                TARGET,
                null,
                List.of(),
                List.of());
        var board = Board.EMPTY.withSubmissions(List.of(locked));
        assertThat(lastSpecial(board, mimic)).isEqualTo(new Candidate.PlaySpecial(SpecialAction.MIMIC, target));
        assertThat(lastSpecial(board, blocked)).isNull();
        assertThat(lastSpecial(Board.EMPTY, mimic)).isNull();
    }

    private static Candidate.PlaySpecial lastSpecial(Board board, PlayableSpecial mimic) {
        var rewrite = new PlayableSpecial(SpecialAction.REWRITE, TargetShape.EVENT_OUTCOME);
        var round = new ActionRound(1, 3, List.of(), List.of(), List.of(rewrite, mimic));
        var view =
                new EntitledObservation(0, Faction.REVISIONISTS, PolicyFixtures.events(), List.of(RIVAL), round, board);
        var decision = BaselinePolicies.MONTE_CARLO.policy().decide(view, Set.of(), seed(5));
        var plan = (Candidate.RoundPlan) ((PolicyDecision.Chosen) decision).candidate();
        return plan.special();
    }

    @Test
    void publicSignalsBiasARepeatableSampleAndPreserveTheObservation() {
        var previous = new Board.ActionSummary(RIVAL, CardCategory.PROBABILITY_SHIFTER, Board.ActionFamily.CARD, false);
        var summary = new Board.RoundSummary(2, List.of(previous));
        var view = withSignals(summary);
        var before = withSignals(summary);
        var pressure = new RivalPressure(view, LAST, seed(5));
        var repeated = new RivalPressure(view, LAST, seed(5));
        var changed = new RivalPressure(view, LAST, seed(6));
        assertThat(values(pressure))
                .hasSize(64)
                .containsExactly(values(repeated))
                .isNotEqualTo(values(changed));
        assertThat(total(pressure)).isGreaterThan(total(new RivalPressure(observation(Board.EMPTY), LAST, seed(5))));
        // In the last round, rivals who held back have more support cards left.
        assertThat(total(pressure)).isLessThan(total(new RivalPressure(withSignals(null), LAST, seed(5))));
        assertThat(view).isEqualTo(before);
    }

    @Test
    void scoringAdditionalAlternativesConsumesNoMoreEntropy() {
        var view = PolicyFixtures.actionRound(Faction.REVISIONISTS);
        var round = (ActionRound) view.window();
        var entropy = spy(PolicyEntropy.derive(5, view.seatIndex(), round.ref(), 0));
        var forecast = new ReversalForecast(view, round, entropy);
        clearInvocations(entropy);

        int alternatives = 0;
        for (var event : view.events()) {
            for (var outcome : event.outcomes()) {
                var target = new Target.EventOutcome(event.eventId(), outcome.outcomeId());
                var push = new Candidate.PlayCard(PUSH.card().cardInstanceId(), target);
                var rewrite = new Candidate.PlaySpecial(SpecialAction.REWRITE, target);
                assertThat(forecast.bonus(push, rewrite)).isNotNegative();
                alternatives++;
            }
        }
        assertThat(alternatives).isGreaterThan(1);
        verifyNoInteractions(entropy);
    }

    @Test
    void completeDecisionConsumesExactlyOneSampleAndPreservesTheEntireObservation() {
        var before = PolicyFixtures.actionRound(Faction.REVISIONISTS);
        var view = PolicyFixtures.actionRound(Faction.REVISIONISTS);
        var round = (ActionRound) view.window();
        var expected = PolicyEntropy.derive(5, view.seatIndex(), round.ref(), 0);
        var actual = PolicyEntropy.derive(5, view.seatIndex(), round.ref(), 0);
        var sample = new RivalPressure(PolicyFixtures.actionRound(Faction.REVISIONISTS), round, expected);
        assertThat(total(sample)).isPositive();

        var decision = BaselinePolicies.MONTE_CARLO.policy().decide(view, Set.of(), actual);

        assertThat(decision).isInstanceOf(PolicyDecision.Chosen.class);
        assertThat(view).isEqualTo(before);
        for (int i = 0; i < 8; i++) {
            assertThat(actual.nextIndex(Integer.MAX_VALUE)).isEqualTo(expected.nextIndex(Integer.MAX_VALUE));
        }
    }

    private static int[] values(RivalPressure pressure) {
        return IntStream.range(0, RivalPressure.TRIALS)
                .map(i -> pressure.at(TARGET, i))
                .toArray();
    }

    private static int total(RivalPressure pressure) {
        return IntStream.of(values(pressure)).sum();
    }

    @Test
    void aLiveZeroWeightTieStillAllowsAPersonalReversal() {
        var event = new EventView(
                EVENT,
                List.of(
                        new OutcomeView(LEADER, 50, 0),
                        new OutcomeView(SECOND, 30, 100),
                        new OutcomeView(TARGET, 20, 0)));
        var view = new EntitledObservation(0, Faction.REVISIONISTS, List.of(event), List.of(), LAST, Board.EMPTY);
        var target = new Target.EventOutcome(EVENT, TARGET);
        var play = new Candidate.PlayCard(PUSH.card().cardInstanceId(), target);
        var rewrite = new Candidate.PlaySpecial(SpecialAction.REWRITE, target);
        assertThat(new ReversalForecast(view, LAST, seed(5)).bonus(play, rewrite))
                .isEqualTo(2 * RivalPressure.TRIALS);
    }

    @Test
    void onlyStrictPersonalReversalsCount() {
        assertThat(ReversalForecast.decisiveTrials(new int[] {-1, 0, 9, 10, 11}, 10))
                .isEqualTo(2);
    }

    @Test
    void mimicOnlyCopiesCurrentSupportForTheLockedTarget() {
        var current = mock(PolicyEntropy.class);
        // A draw of zero always adds eight. Copying that eight beats the twelve-point gap.
        assertThat(mimicBonus(3, current)).isEqualTo(6 * RivalPressure.TRIALS - 60);
        var absent = mock(PolicyEntropy.class);
        when(absent.nextIndex(100)).thenReturn(99);
        assertThat(mimicBonus(3, absent)).isEqualTo(-60);
        var later = mock(PolicyEntropy.class);
        // Only the first trial has a single shift, in round three. Two shifts win without us.
        when(later.nextIndex(100)).thenReturn(99, 0);
        assertThat(mimicBonus(2, later)).isEqualTo(-60);
    }

    private static int mimicBonus(int number, PolicyEntropy entropy) {
        var declaration = new Board.PublicDeclaration(RIVAL, DeclarationMode.RALLY, EVENT, TARGET);
        var locked = new Board.OwnSubmission(
                WindowKind.ACTION_ROUND,
                1,
                null,
                null,
                SpecialAction.REWRITE,
                EVENT,
                TARGET,
                null,
                List.of(),
                List.of());
        var board = new Board(List.of(declaration), null, List.of(), null, List.of()).withSubmissions(List.of(locked));
        var event = new EventView(EVENT, List.of(new OutcomeView(LEADER, 56, 56), new OutcomeView(TARGET, 44, 44)));
        var mimic = new PlayableSpecial(SpecialAction.MIMIC, TargetShape.EVENT_OUTCOME);
        var round = new ActionRound(1, number, List.of(), List.of(), List.of(mimic));
        var view = new EntitledObservation(0, Faction.REVISIONISTS, List.of(event), List.of(RIVAL), round, board);
        return new EraForecast(view, round, entropy)
                .bonus(null, new Candidate.PlaySpecial(SpecialAction.MIMIC, new Target.EventOutcome(EVENT, TARGET)));
    }

    @Test
    void lockedTargetMustBeatBothOpeningLeadersEvenWhenOneHasFallen() {
        var locked = new Board.OwnSubmission(
                WindowKind.ACTION_ROUND,
                1,
                null,
                null,
                SpecialAction.REWRITE,
                EVENT,
                TARGET,
                null,
                List.of(),
                List.of());
        var board = Board.EMPTY.withSubmissions(List.of(locked));
        var card = new Candidate.PlayCard(PUSH.card().cardInstanceId(), new Target.EventOutcome(EVENT, TARGET));
        assertThat(lockedBonus(board, card, 40)).isZero();
        assertThat(lockedBonus(board, card, 35)).isEqualTo(2 * RivalPressure.TRIALS);
        assertThat(lockedBonus(board, card, 18)).isZero();
        assertThat(lockedBonus(Board.EMPTY, card, 35)).isZero();
    }

    private static int lockedBonus(Board board, Candidate.PlayCard card, int second) {
        var event = new EventView(
                EVENT,
                List.of(
                        new OutcomeView(LEADER, 40, 15),
                        new OutcomeView(SECOND, 40, second),
                        new OutcomeView(TARGET, 20, 20)));
        var view = new EntitledObservation(0, Faction.REVISIONISTS, List.of(event), List.of(), LAST, board);
        int predicted = new EraForecast(view, LAST, seed(5)).bonus(card, null);
        int reference = new ReversalForecast(view, LAST, seed(5)).bonus(card, null);
        assertThat(predicted).isEqualTo(3 * reference);
        return reference;
    }

    @Test
    void retriesExcludeTheSubmittedPlanAndOtherSeatsKeepTheirControl() {
        var policy = BaselinePolicies.MONTE_CARLO.policy();
        var observations = PinnedDecisions.corpus();
        var before = PinnedDecisions.corpus();
        for (var view : observations) {
            var ref = view.window().ref();
            var decision = policy.decide(view, Set.of(), PolicyEntropy.derive(8, 0, ref, 0));
            assertThat(policy.decide(view, Set.of(), PolicyEntropy.derive(8, 0, ref, 0)))
                    .isEqualTo(decision);
            if (view.faction() != Faction.REVISIONISTS || !(view.window() instanceof ActionRound)) {
                assertThat(decision)
                        .isEqualTo(BaselinePolicies.REVERSAL
                                .policy()
                                .decide(view, Set.of(), PolicyEntropy.derive(8, 0, ref, 0)));
            } else if (decision instanceof PolicyDecision.Chosen(var choice)) {
                assertThat(policy.decide(view, Set.of(choice), PolicyEntropy.derive(8, 0, ref, 1)))
                        .isNotEqualTo(decision);
            }
        }
        assertThat(observations).isEqualTo(before);
    }
}
